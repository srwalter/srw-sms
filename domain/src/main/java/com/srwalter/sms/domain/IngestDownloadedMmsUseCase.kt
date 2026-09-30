package com.srwalter.sms.domain

import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsAckSender
import com.srwalter.sms.domain.ports.MmsPartFileWriter
import com.srwalter.sms.domain.ports.MmsPduParser
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.TelephonyMmsWriter
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMmsDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import com.srwalter.sms.model.ThreadSummary
import java.io.File

data class IngestMmsMessageResult(
    val message: Message?,
    val thread: ThreadSummary?,
    val folder: Folder?,
    val duplicate: Boolean,
    val detail: String,
)

/**
 * After RetrieveConf is on disk: parse parts, dual-write provider + Room, spam/folder/notify (PR14).
 */
class IngestDownloadedMmsUseCase(
    private val pendingRepository: MmsPendingRepository,
    private val messageRepository: MessageRepository,
    private val pduParser: MmsPduParser,
    private val partFileWriter: MmsPartFileWriter,
    private val telephonyMmsWriter: TelephonyMmsWriter,
    private val contactRepository: ContactRepository,
    private val spamClassifier: SpamClassifier,
    private val notifier: Notifier,
    private val ackSender: MmsAckSender,
    /** Device line numbers used to exclude self from group thread keys. */
    private val selfNumbers: () -> Set<String> = { emptySet() },
) {
    suspend fun ingest(pendingId: Long, localPath: String? = null, pduBytes: ByteArray? = null): IngestMmsMessageResult {
        val pending = pendingRepository.getById(pendingId)
            ?: return IngestMmsMessageResult(null, null, null, false, "not_found")

        val existingMessageId = pending.messageId
        if (existingMessageId != null) {
            val msg = messageRepository.getMessage(existingMessageId)
            val thread = msg?.let { messageRepository.getThread(it.threadId) }
            return IngestMmsMessageResult(msg, thread, thread?.folder, duplicate = true, detail = "already_ingested")
        }

        val bytes = pduBytes
            ?: localPath?.let { path -> runCatching { File(path).readBytes() }.getOrNull() }
            ?: pending.localPath?.let { path -> runCatching { File(path).readBytes() }.getOrNull() }
            ?: return IngestMmsMessageResult(null, null, null, false, "no_pdu_bytes")

        if (bytes.isEmpty()) {
            return IngestMmsMessageResult(null, null, null, false, "empty_pdu")
        }

        val pduSha = Idempotency.sha256Hex(bytes)
        val key = Idempotency.mmsKey(
            transactionId = pending.transactionId,
            contentLocation = pending.contentLocation,
            pduSha256OrEmpty = pduSha,
            subscriptionId = pending.subscriptionId,
        )
        messageRepository.findByIdempotencyKey(key)?.let { existing ->
            val thread = messageRepository.getThread(existing.threadId)
            pendingRepository.markDownloadResult(
                id = pendingId,
                status = MmsPendingStatus.DOWNLOADED,
                detail = "ingested_duplicate",
                localPath = pending.localPath ?: localPath,
                attempts = pending.attemptCount,
                messageId = existing.id,
            )
            pendingRepository.delete(pendingId)
            return IngestMmsMessageResult(existing, thread, thread?.folder, duplicate = true, detail = "duplicate_key")
        }

        val parsed = pduParser.parseRetrieveConf(bytes)
        val from = cleanAddress(parsed.fromAddress)
            ?: cleanAddress(pending.fromAddress)
            ?: "unknown"
        val toAddrs = parsed.toAddresses.mapNotNull { cleanAddress(it) }
        val peers = GroupParticipants.remoteParticipants(
            from = from,
            toAddresses = toAddrs,
            selfNumbers = selfNumbers(),
        )
        val subject = parsed.subject?.takeIf { it.isNotBlank() } ?: pending.subject
        val usableParts = parsed.parts.filterNot { isJunkDisplayPart(it.contentType, it.data) }
        val textBody = buildTextBody(usableParts.map { it.contentType to it.data })
        // Keep real SMIL on disk for layout; drop junk tokens and raw PDU dumps from UX parts.
        val partsToStore = usableParts.filterNot {
            it.contentType.equals("application/vnd.wap.mms-message", ignoreCase = true)
        }.ifEmpty { usableParts }
        val attachmentDrafts = partFileWriter.writeParts(partsToStore)
        // Prefer non-smil non-raw for provider binary parts (SMIL optional for interop)
        val providerParts = attachmentDrafts.filterNot {
            it.contentType.equals("application/smil", ignoreCase = true) ||
                it.contentType.equals("application/smil+xml", ignoreCase = true) ||
                it.contentType.equals("application/vnd.wap.mms-message", ignoreCase = true)
        }

        val match = spamClassifier.classify(from, listOfNotNull(subject, textBody).joinToString("\n"))
        val contact = contactRepository.resolve(from)

        val provider = telephonyMmsWriter.insertInbox(
            address = from,
            subject = subject,
            body = textBody,
            timestampMs = pending.receivedAtEpochMs,
            subscriptionId = pending.subscriptionId,
            parts = providerParts.ifEmpty { attachmentDrafts },
            recipients = peers,
        )

        // Merge provider part ids when available
        val partsWithIds = attachmentDrafts.mapIndexed { index, draft ->
            val pid = provider.partIds.getOrNull(index)
            if (pid != null) draft.copy(providerPartId = pid) else draft
        }

        val draft = InboundMmsDraft(
            idempotencyKey = key,
            address = from,
            senderAddress = from,
            body = textBody.ifBlank {
                when {
                    !subject.isNullOrBlank() -> subject
                    partsWithIds.any { it.contentType.startsWith("image/") } -> "(image)"
                    partsWithIds.any {
                        it.contentType.startsWith("video/") || it.contentType.startsWith("audio/")
                    } -> "(media)"
                    partsWithIds.any {
                        !it.contentType.contains("smil", ignoreCase = true)
                    } -> "(attachment)"
                    else -> "(MMS)"
                }
            },
            subject = subject,
            timestamp = pending.receivedAtEpochMs,
            subscriptionId = pending.subscriptionId,
            providerMmsId = provider.providerMmsId,
            providerThreadId = provider.providerThreadId,
            isSpam = match != null,
            spamMatchedRuleId = match?.ruleId,
            needsProviderSync = !provider.success,
            attachments = partsWithIds,
            recipients = peers,
        )

        val message = messageRepository.upsertInboundMms(draft)

        // Link Contacts for every remote participant so group threads land in Contacts.
        var anyLinked = false
        for (peer in peers) {
            val resolved = if (PhoneNormalize.sameAddress(peer, from)) {
                contact
            } else {
                contactRepository.resolve(peer)
            }
            if (resolved != null) {
                messageRepository.linkContact(
                    threadId = message.threadId,
                    address = peer,
                    contactId = resolved.contactId,
                    displayName = resolved.displayName,
                    photoUri = resolved.photoUri,
                )
                anyLinked = true
            }
        }
        if (!anyLinked) {
            messageRepository.recomputeThreadFolder(message.threadId)
        }

        pendingRepository.markDownloadResult(
            id = pendingId,
            status = MmsPendingStatus.DOWNLOADED,
            detail = if (provider.success) "ingested" else "ingested_provider_fail:${provider.errorMessage}",
            localPath = pending.localPath ?: localPath,
            attempts = pending.attemptCount,
            messageId = message.id,
        )
        // Fully ingested into a conversation — drop from the pending queue.
        pendingRepository.delete(pendingId)

        // Soft-fail NotifyResp
        runCatching {
            ackSender.sendNotifyResp(
                contentLocation = pending.contentLocation,
                transactionId = pending.transactionId,
                subscriptionId = pending.subscriptionId,
            )
        }

        val thread = messageRepository.getThread(message.threadId)
            ?: ThreadSummary(
                id = message.threadId,
                normalizedAddressKey = from,
                folder = if (match != null) Folder.SPAM else Folder.INBOX,
            )
        // Reactions: only notify when they target a message we sent (OUT).
        val shouldNotify = if (message.isReaction) {
            val targetId = message.reactionToMessageId
            targetId != null &&
                messageRepository.getMessage(targetId)?.direction == Direction.OUT
        } else {
            true
        }
        if (shouldNotify) {
            notifier.onNewMessage(thread, message, thread.folder)
        }
        return IngestMmsMessageResult(
            message = message,
            thread = thread,
            folder = thread.folder,
            duplicate = false,
            detail = "ok",
        )
    }

    private fun buildTextBody(parts: List<Pair<String, ByteArray>>): String {
        return parts
            .filter { (ct, _) ->
                ct.startsWith("text/plain", ignoreCase = true) ||
                    ct.startsWith("text/html", ignoreCase = true)
            }
            .mapNotNull { (ct, data) ->
                val raw = runCatching { data.toString(Charsets.UTF_8).trim() }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (ct.startsWith("text/html", ignoreCase = true)) {
                    raw.replace(Regex("(?is)<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                        .takeIf { it.isNotBlank() }
                } else {
                    raw
                }
            }
            .joinToString("\n")
            .trim()
    }

    /** Drop content-type crumbs mis-parsed as parts (old RetrieveConf bug). */
    private fun isJunkDisplayPart(contentType: String, data: ByteArray): Boolean {
        if (data.isEmpty()) return true
        if (contentType.contains("smil", ignoreCase = true)) {
            val s = runCatching { data.toString(Charsets.UTF_8) }.getOrDefault("")
            if (!s.contains('<') || s.length < 20) return true
            if (s.contains("application/smil") && !s.contains("<smil", ignoreCase = true)) return true
        }
        if (contentType.startsWith("text/") && data.size < 48) {
            val s = runCatching { data.toString(Charsets.UTF_8).trim() }.getOrDefault("")
            if (s.startsWith("application/", ignoreCase = true)) return true
            if (s.startsWith("charset=", ignoreCase = true) && s.length < 40) return true
        }
        return false
    }

    private fun cleanAddress(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val s = raw.trim().substringBefore('/').trim()
        return s.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }?.take(32)
    }
}
