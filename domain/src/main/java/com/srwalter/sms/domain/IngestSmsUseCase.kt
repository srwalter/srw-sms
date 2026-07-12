package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.Participant
import com.srwalter.sms.model.ThreadSummary

data class ParsedInboundSms(
    val address: String,
    val body: String,
    val timestamp: Long,
    val subscriptionId: Int,
    val serviceCenter: String? = null,
    val pduSha256: String = "",
    val format: String = "3gpp",
)

data class IngestResult(
    val message: Message,
    val thread: ThreadSummary,
    val folder: Folder,
    val duplicate: Boolean,
)

/**
 * Failure-aware SMS ingest: Room durability first, provider best-effort dual-write.
 */
class IngestSmsUseCase(
    private val messageRepository: MessageRepository,
    private val telephonySmsWriter: TelephonySmsWriter,
    private val contactRepository: ContactRepository,
    private val spamClassifier: SpamClassifier,
    private val notifier: Notifier,
    private val onProviderSyncNeeded: (suspend (InboundMessageDraft) -> Unit)? = null,
) {
    suspend fun ingest(parsed: ParsedInboundSms): IngestResult {
        val key = Idempotency.smsKey(
            subscriptionId = parsed.subscriptionId,
            originatingAddress = parsed.address,
            serviceCenter = parsed.serviceCenter,
            timestampMillis = parsed.timestamp,
            body = parsed.body,
            pduBlobSha256OrEmpty = parsed.pduSha256,
            format = parsed.format,
        )
        messageRepository.findByIdempotencyKey(key)?.let { existing ->
            val thread = messageRepository.getThread(existing.threadId)
                ?: ThreadSummary(
                    id = existing.threadId,
                    normalizedAddressKey = parsed.address,
                    folder = Folder.INBOX,
                )
            return IngestResult(existing, thread, thread.folder, duplicate = true)
        }

        val match = spamClassifier.classify(parsed.address, parsed.body)
        val contact = contactRepository.resolve(parsed.address)

        val provider = telephonySmsWriter.insertInbox(
            address = parsed.address,
            body = parsed.body,
            timestamp = parsed.timestamp,
            subscriptionId = parsed.subscriptionId,
        )

        val draft = InboundMessageDraft(
            idempotencyKey = key,
            address = parsed.address,
            senderAddress = parsed.address,
            body = parsed.body,
            timestamp = parsed.timestamp,
            subscriptionId = parsed.subscriptionId,
            providerSmsId = provider.providerSmsId,
            providerThreadId = provider.providerThreadId,
            isSpam = match != null,
            spamMatchedRuleId = match?.ruleId,
            needsProviderSync = !provider.success,
            pduSha256 = parsed.pduSha256,
        )

        val message = messageRepository.upsertInbound(draft)

        if (contact != null) {
            messageRepository.linkContact(
                threadId = message.threadId,
                address = parsed.address,
                contactId = contact.contactId,
                displayName = contact.displayName,
                photoUri = contact.photoUri,
            )
        } else {
            messageRepository.recomputeThreadFolder(message.threadId)
        }

        if (!provider.success) {
            onProviderSyncNeeded?.invoke(draft.copy(needsProviderSync = true))
        }

        val thread = messageRepository.getThread(message.threadId)
            ?: ThreadSummary(
                id = message.threadId,
                normalizedAddressKey = parsed.address,
                folder = if (match != null) Folder.SPAM else Folder.INBOX,
            )
        val folder = thread.folder
        // Reactions: only notify when they target a message we sent (OUT).
        val shouldNotify = if (message.isReaction) {
            val targetId = message.reactionToMessageId
            targetId != null &&
                messageRepository.getMessage(targetId)?.direction == Direction.OUT
        } else {
            true
        }
        if (shouldNotify) {
            notifier.onNewMessage(thread, message, folder)
        }
        return IngestResult(message, thread, folder, duplicate = false)
    }

    companion object {
        fun provisionalFolder(
            isSpam: Boolean,
            hasKnownContact: Boolean,
        ): Folder = FolderRouter.recomputeThreadFolder(
            folderOverride = null,
            participants = listOf(
                Participant("x", contactId = if (hasKnownContact) 1L else null),
            ),
            messages = emptyList(), // used only when no inbound — for pure contact path
        ).let {
            // When no messages, router uses hasKnownContact only
            when {
                isSpam -> Folder.SPAM
                hasKnownContact -> Folder.CONTACTS
                else -> Folder.INBOX
            }
        }
    }
}
