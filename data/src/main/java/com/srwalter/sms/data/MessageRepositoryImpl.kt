package com.srwalter.sms.data

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import androidx.room.withTransaction
import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.data.db.AttachmentEntity
import com.srwalter.sms.data.db.MessageEntity
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.data.db.ThreadEntity
import com.srwalter.sms.data.db.ThreadParticipantEntity
import com.srwalter.sms.domain.FolderRouter
import com.srwalter.sms.domain.ReactionParser
import com.srwalter.sms.domain.ports.HistoryImportRow
import com.srwalter.sms.domain.ports.HistoryMmsImportRow
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.InboundMmsDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.OutboundMmsDraft
import com.srwalter.sms.model.Participant
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.io.File

class MessageRepositoryImpl(
    private val db: SrwSmsDatabase,
    private val appContext: Context? = null,
    private val gates: ProviderWriteGates? = null,
) : MessageRepository {

    private val threads = db.threadDao()
    private val participants = db.participantDao()
    private val messages = db.messageDao()
    private val attachments = db.attachmentDao()

    override suspend fun findByIdempotencyKey(key: String): Message? =
        messages.findByIdempotencyKey(key)?.toModel()

    override suspend fun upsertInbound(msg: InboundMessageDraft): Message {
        val existing = messages.findByIdempotencyKey(msg.idempotencyKey)
        if (existing != null) return existing.toModel()

        val reaction = ReactionParser.parse(msg.body)
        val snippet = reaction?.let { "Reacted ${it.emoji}" } ?: msg.body

        val addressKey = PhoneNormalize.normalizedAddressKey(listOf(msg.address))
        val threadId = ensureThread(
            addressKey = addressKey,
            address = msg.address,
            providerThreadId = msg.providerThreadId,
            displayName = msg.address,
            direction = Direction.IN,
            body = snippet,
            timestamp = msg.timestamp,
            isSpam = msg.isSpam && reaction == null,
        )
        clearArchiveOverride(threadId)

        val targetId = reaction?.let { findReactionTarget(threadId, it.targetBody) }

        val entity = MessageEntity(
            thread_id = threadId,
            provider_sms_id = msg.providerSmsId,
            idempotency_key = msg.idempotencyKey,
            type = "SMS",
            direction = Direction.IN.name,
            sender_address = msg.senderAddress,
            body = msg.body,
            timestamp = msg.timestamp,
            subscription_id = msg.subscriptionId,
            status = MessageStatus.RECEIVED.name,
            read = false,
            is_spam = msg.isSpam && reaction == null,
            spam_matched_rule_id = if (reaction == null) msg.spamMatchedRuleId else null,
            needs_provider_sync = msg.needsProviderSync,
            reaction_emoji = reaction?.emoji,
            reaction_to_message_id = targetId,
        )
        val id = messages.insert(entity)
        recomputeThreadFolder(threadId)
        return messages.getById(id)!!.toModel()
    }

    override suspend fun upsertInboundMms(msg: InboundMmsDraft): Message {
        val existing = messages.findByIdempotencyKey(msg.idempotencyKey)
        if (existing != null) return existing.toModel()

        // Group RCS reactions often arrive as MMS text parts, not SMS.
        val reaction = ReactionParser.parse(msg.body)
        val snippet = when {
            reaction != null -> "Reacted ${reaction.emoji}"
            else -> buildString {
                if (!msg.subject.isNullOrBlank()) append(msg.subject)
                if (msg.body.isNotBlank()) {
                    if (isNotEmpty()) append(" — ")
                    append(msg.body)
                }
                if (isEmpty() && msg.attachments.isNotEmpty()) {
                    append(msg.attachments.first().contentType)
                }
                if (isEmpty()) append("MMS")
            }
        }
        val peers = msg.recipients.ifEmpty { listOf(msg.address) }
            .map { PhoneNormalize.normalize(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        val addressKey = PhoneNormalize.normalizedAddressKey(peers)
        val display = if (peers.size > 1) {
            peers.joinToString(", ")
        } else {
            msg.address
        }
        val threadId = ensureThread(
            addressKey = addressKey,
            address = msg.address,
            providerThreadId = msg.providerThreadId,
            displayName = display,
            direction = Direction.IN,
            body = snippet,
            timestamp = msg.timestamp,
            isSpam = msg.isSpam && reaction == null,
            recipients = peers,
        )
        clearArchiveOverride(threadId)

        val targetId = reaction?.let { findReactionTarget(threadId, it.targetBody) }

        val entity = MessageEntity(
            thread_id = threadId,
            provider_mms_id = msg.providerMmsId,
            idempotency_key = msg.idempotencyKey,
            type = "MMS",
            direction = Direction.IN.name,
            sender_address = msg.senderAddress,
            body = msg.body.ifBlank { snippet },
            subject = msg.subject,
            timestamp = msg.timestamp,
            subscription_id = msg.subscriptionId,
            status = MessageStatus.RECEIVED.name,
            read = false,
            is_spam = msg.isSpam && reaction == null,
            spam_matched_rule_id = if (reaction == null) msg.spamMatchedRuleId else null,
            needs_provider_sync = msg.needsProviderSync,
            reaction_emoji = reaction?.emoji,
            reaction_to_message_id = targetId,
        )
        val id = messages.insert(entity)
        if (msg.attachments.isNotEmpty() && reaction == null) {
            attachments.insertAll(
                msg.attachments.map { a ->
                    AttachmentEntity(
                        message_id = id,
                        part_index = a.partIndex,
                        content_type = a.contentType,
                        file_name = a.fileName,
                        local_path = a.localPath,
                        size_bytes = a.sizeBytes,
                        provider_part_id = a.providerPartId,
                    )
                },
            )
        }
        recomputeThreadFolder(threadId)
        return messages.getById(id)!!.toModel()
    }

    override fun observeAttachmentsForThread(threadId: Long): Flow<List<Attachment>> =
        attachments.observeForThread(threadId).map { list -> list.map { it.toModel() } }

    override suspend fun listAttachments(messageId: Long): List<Attachment> =
        attachments.listForMessage(messageId).map { it.toModel() }

    override suspend fun upsertOutbound(msg: OutboundMessageDraft): Message {
        val existing = messages.findByIdempotencyKey(msg.idempotencyKey)
        if (existing != null) return existing.toModel()

        val addressKey = PhoneNormalize.normalizedAddressKey(listOf(msg.address))
        val threadId = ensureThread(
            addressKey = addressKey,
            address = msg.address,
            providerThreadId = msg.providerThreadId,
            displayName = msg.address,
            direction = Direction.OUT,
            body = msg.body,
            timestamp = msg.timestamp,
            isSpam = false,
        )

        val entity = MessageEntity(
            thread_id = threadId,
            provider_sms_id = msg.providerSmsId,
            idempotency_key = msg.idempotencyKey,
            type = "SMS",
            direction = Direction.OUT.name,
            sender_address = msg.address,
            body = msg.body,
            timestamp = msg.timestamp,
            subscription_id = msg.subscriptionId,
            status = msg.status.name,
            read = true,
            is_spam = false,
            needs_provider_sync = msg.providerSmsId == null,
        )
        val id = messages.insert(entity)
        recomputeThreadFolder(threadId)
        return messages.getById(id)!!.toModel()
    }

    override suspend fun upsertOutboundMms(msg: OutboundMmsDraft): Message {
        val existing = messages.findByIdempotencyKey(msg.idempotencyKey)
        if (existing != null) return existing.toModel()

        val addressKey = PhoneNormalize.normalizedAddressKey(msg.recipients.ifEmpty { listOf(msg.address) })
        val display = if (msg.recipients.size > 1) {
            msg.recipients.joinToString(", ")
        } else {
            msg.address
        }
        val snippet = buildString {
            if (!msg.subject.isNullOrBlank()) append(msg.subject)
            if (msg.body.isNotBlank()) {
                if (isNotEmpty()) append(" — ")
                append(msg.body)
            }
            if (isEmpty() && msg.attachments.isNotEmpty()) append(msg.attachments.first().contentType)
            if (isEmpty()) append("MMS")
        }
        val threadId = ensureThread(
            addressKey = addressKey,
            address = msg.address,
            providerThreadId = msg.providerThreadId,
            displayName = display,
            direction = Direction.OUT,
            body = snippet,
            timestamp = msg.timestamp,
            isSpam = false,
            recipients = msg.recipients,
        )

        val entity = MessageEntity(
            thread_id = threadId,
            provider_mms_id = msg.providerMmsId,
            idempotency_key = msg.idempotencyKey,
            type = "MMS",
            direction = Direction.OUT.name,
            sender_address = msg.address,
            body = msg.body.ifBlank { snippet },
            subject = msg.subject,
            timestamp = msg.timestamp,
            subscription_id = msg.subscriptionId,
            status = msg.status.name,
            read = true,
            is_spam = false,
            needs_provider_sync = msg.providerMmsId == null,
        )
        val id = messages.insert(entity)
        if (msg.attachments.isNotEmpty()) {
            attachments.insertAll(
                msg.attachments.map { a ->
                    AttachmentEntity(
                        message_id = id,
                        part_index = a.partIndex,
                        content_type = a.contentType,
                        file_name = a.fileName,
                        local_path = a.localPath,
                        size_bytes = a.sizeBytes,
                        provider_part_id = a.providerPartId,
                    )
                },
            )
        }
        recomputeThreadFolder(threadId)
        return messages.getById(id)!!.toModel()
    }

    override suspend fun updateMessageStatus(
        messageId: Long,
        status: MessageStatus,
        providerMmsId: Long?,
    ) {
        val msg = messages.getById(messageId) ?: return
        messages.update(
            msg.copy(
                status = status.name,
                provider_mms_id = providerMmsId ?: msg.provider_mms_id,
            ),
        )
        recomputeThreadFolder(msg.thread_id)
    }

    override suspend fun markRead(threadId: Long, read: Boolean) {
        if (read) {
            messages.markInboundRead(threadId, read = true)
        } else {
            // Mark conversation unread: flag the latest inbound message.
            val latest = messages.latestInbound(threadId)
            if (latest != null) {
                messages.markMessageUnread(latest.id)
            } else {
                // No inbound yet — keep count at 0
            }
        }
        // Recompute unread_count (and folder/snippet) from message rows
        recomputeThreadFolder(threadId)
    }

    override suspend fun markMessageRead(messageId: Long, read: Boolean) {
        val msg = messages.getById(messageId) ?: return
        messages.update(msg.copy(read = read))
        recomputeThreadFolder(msg.thread_id)
    }

    override suspend fun deleteMessage(messageId: Long) {
        val msg = messages.getById(messageId) ?: return
        // Dual-write delete: pending_provider_delete first (anti-resurrection), then provider, then Room.
        msg.provider_sms_id?.let { id ->
            gates?.recordPendingDelete(id, messageId)
            if (bestEffortDeleteProviderSms(id)) {
                gates?.clearPendingDelete(id)
                gates?.logSelfWrite(Telephony.Sms.CONTENT_URI.toString(), id, "DELETE")
            }
        }
        msg.provider_mms_id?.let { id ->
            gates?.recordPendingDelete(id, messageId)
            if (bestEffortDeleteProviderMms(id)) {
                gates?.clearPendingDelete(id)
                gates?.logSelfWrite(Telephony.Mms.CONTENT_URI.toString(), id, "DELETE")
            }
        }
        attachments.listForMessage(messageId).forEach { att ->
            runCatching { File(att.local_path).delete() }
        }
        attachments.deleteForMessage(messageId)
        messages.delete(messageId)
        recomputeThreadFolder(msg.thread_id)
    }

    override suspend fun deleteThread(threadId: Long) {
        val msgs = messages.listForThread(threadId)
        for (msg in msgs) {
            msg.provider_sms_id?.let { id ->
                gates?.recordPendingDelete(id, msg.id)
                if (bestEffortDeleteProviderSms(id)) {
                    gates?.clearPendingDelete(id)
                    gates?.logSelfWrite(Telephony.Sms.CONTENT_URI.toString(), id, "DELETE")
                }
            }
            msg.provider_mms_id?.let { id ->
                gates?.recordPendingDelete(id, msg.id)
                if (bestEffortDeleteProviderMms(id)) {
                    gates?.clearPendingDelete(id)
                    gates?.logSelfWrite(Telephony.Mms.CONTENT_URI.toString(), id, "DELETE")
                }
            }
            attachments.listForMessage(msg.id).forEach { att ->
                runCatching { File(att.local_path).delete() }
            }
            attachments.deleteForMessage(msg.id)
        }
        messages.deleteForThread(threadId)
        threads.delete(threadId)
    }

    override suspend fun deleteAllThreads(folder: Folder) {
        val threadList = threads.getAllByFolder(folder.name)
        for (t in threadList) {
            deleteThread(t.id)
        }
    }

    /** @return true if provider accepted the delete (or row already gone without error). */
    private fun bestEffortDeleteProviderSms(providerId: Long): Boolean {
        val ctx = appContext ?: return false
        return try {
            ctx.contentResolver.delete(
                Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, providerId.toString()),
                null,
                null,
            )
            true
        } catch (t: Throwable) {
            Log.w(TAG, "provider SMS delete failed id=$providerId", t)
            false
        }
    }

    /** @return true if provider accepted the delete (or row already gone without error). */
    private fun bestEffortDeleteProviderMms(providerId: Long): Boolean {
        val ctx = appContext ?: return false
        return try {
            ctx.contentResolver.delete(
                Uri.withAppendedPath(Telephony.Mms.CONTENT_URI, providerId.toString()),
                null,
                null,
            )
            true
        } catch (t: Throwable) {
            Log.w(TAG, "provider MMS delete failed id=$providerId", t)
            false
        }
    }

    override suspend fun setFolderOverride(threadId: Long, folder: Folder?) {
        val t = threads.getById(threadId) ?: return
        threads.update(
            t.copy(
                folder_override = folder?.name,
                folder = folder?.name ?: t.folder,
            ),
        )
        if (folder == null) {
            recomputeThreadFolder(threadId)
        }
    }

    override suspend fun setSnooze(threadId: Long, untilEpochMillis: Long?) {
        val t = threads.getById(threadId) ?: return
        threads.update(
            t.copy(notification_snoozed_until_epoch_millis = untilEpochMillis),
        )
    }

    /** New inbound traffic brings an archived conversation back to Inbox/Contacts/Spam. */
    private suspend fun clearArchiveOverride(threadId: Long) {
        val t = threads.getById(threadId) ?: return
        if (t.folder_override == Folder.ARCHIVE.name) {
            threads.update(t.copy(folder_override = null))
        }
    }

    /**
     * Best match for a reaction target: exact body, else contains, newest non-reaction first.
     */
    private suspend fun findReactionTarget(threadId: Long, targetBody: String): Long? {
        val needle = ReactionParser.normalizeText(targetBody)
        if (needle.isEmpty()) return null
        val candidates = messages.listForThread(threadId)
            .filter { it.reaction_emoji == null }
            .sortedByDescending { it.timestamp }
        fun bodyOf(m: MessageEntity) = ReactionParser.normalizeText(m.body)
        candidates.firstOrNull { bodyOf(it) == needle }?.id?.let { return it }
        candidates.firstOrNull {
            val b = bodyOf(it)
            b.contains(needle) || (needle.contains(b) && b.length >= 3)
        }?.id?.let { return it }
        return candidates.firstOrNull {
            bodyOf(it).equals(needle, ignoreCase = true)
        }?.id
    }

    override suspend fun setThreadCustomTitle(threadId: Long, title: String?) {
        val t = threads.getById(threadId) ?: return
        val cleaned = title?.trim()?.takeIf { it.isNotEmpty() }
        if (cleaned != null) {
            threads.update(
                t.copy(
                    custom_title = cleaned,
                    display_name = cleaned, // keep in sync for older readers
                ),
            )
        } else {
            // Restore auto title from roster
            val parts = participants.forThread(threadId)
            val auto = if (t.is_group && parts.isNotEmpty()) {
                parts.joinToString(", ") { p ->
                    p.display_name_cache?.takeIf { it.isNotBlank() } ?: p.address
                }
            } else {
                t.normalized_address_key.substringBefore('\u001F').ifBlank { t.display_name }
            }
            threads.update(
                t.copy(
                    custom_title = null,
                    display_name = auto.ifBlank { t.display_name },
                ),
            )
        }
    }

    override suspend fun recomputeThreadFolder(threadId: Long) {
        val t = threads.getById(threadId) ?: return
        val parts = participants.forThread(threadId).map { it.toModel() }
        val msgs = messages.listForThread(threadId).map { it.toModel() }
        val override = t.folder_override?.let { Folder.valueOf(it) }
        val folder = FolderRouter.recomputeThreadFolder(override, parts, msgs)
        val latest = msgs.maxByOrNull { it.timestamp }
        val lastInbound = msgs.filter { it.direction == Direction.IN }.maxByOrNull { it.timestamp }
        val unread = msgs.count {
            it.direction == Direction.IN && !it.read && !it.isReaction
        }
        val latestForSnippet = msgs
            .filter { !it.isReaction }
            .maxByOrNull { it.timestamp }
            ?: latest
        val snippetText = when {
            latestForSnippet == null -> t.snippet
            latest?.isReaction == true && latest.reactionEmoji != null ->
                "Reacted ${latest.reactionEmoji}"
            else -> latestForSnippet.body.take(120)
        }
        threads.update(
            t.copy(
                folder = folder.name,
                snippet = snippetText,
                last_message_timestamp = latest?.timestamp ?: t.last_message_timestamp,
                last_inbound_timestamp = lastInbound?.timestamp ?: t.last_inbound_timestamp,
                unread_count = unread,
            ),
        )
    }

    override fun observeThreads(folder: Folder): Flow<List<ThreadSummary>> =
        threads.observeByFolder(folder.name).map { list -> list.map { it.toModel() } }

    /** Build a map of address → display name from thread participants. */
    private suspend fun displayNameMap(threadId: Long): Map<String, String> {
        return participants.forThread(threadId)
            .filter { !it.display_name_cache.isNullOrBlank() }
            .associate { it.address to it.display_name_cache!! }
    }

    /** Enrich [MessageEntity] with sender contact name when available. */
    private fun MessageEntity.toModel(nameCache: Map<String, String>): Message = Message(
        id = id,
        threadId = thread_id,
        providerSmsId = provider_sms_id,
        providerMmsId = provider_mms_id,
        idempotencyKey = idempotency_key,
        type = com.srwalter.sms.model.MessageType.valueOf(type),
        direction = Direction.valueOf(direction),
        senderAddress = sender_address,
        body = body,
        subject = subject,
        timestamp = timestamp,
        subscriptionId = subscription_id,
        status = MessageStatus.valueOf(status),
        read = read,
        seen = seen,
        spamMatchedRuleId = spam_matched_rule_id,
        isSpam = is_spam,
        needsProviderSync = needs_provider_sync,
        reactionEmoji = reaction_emoji,
        reactionToMessageId = reaction_to_message_id,
        senderDisplayName = nameCache[sender_address],
    )

    override fun observeMessages(threadId: Long): Flow<List<Message>> {
        // Participants are loaded once; messages flow updates independently.
        // We use combine so that when participants change (contact refresh) the map is rebuilt.
        val participantFlow: Flow<Map<String, String>> = kotlinx.coroutines.flow.flow {
            emit(displayNameMap(threadId))
        }
        return kotlinx.coroutines.flow.combine(
            messages.observeForThread(threadId),
            participantFlow,
        ) { msgEntities, names ->
            msgEntities.map { it.toModel(names) }
        }
    }

    override suspend fun getThread(threadId: Long): ThreadSummary? =
        threads.getById(threadId)?.toModel()

    override suspend fun getThreadByAddressKey(normalizedAddressKey: String): ThreadSummary? =
        threads.getByAddressKey(normalizedAddressKey)?.toModel()

    override suspend fun getParticipants(threadId: Long): List<Participant> =
        participants.forThread(threadId).map { it.toModel() }

    override suspend fun getMessage(messageId: Long): Message? =
        messages.getById(messageId)?.toModel()

    override suspend fun listMessagesForThread(threadId: Long): List<Message> {
        val names = displayNameMap(threadId)
        return messages.listForThread(threadId).map { it.toModel(names) }
    }

    override suspend fun linkContact(
        threadId: Long,
        address: String,
        contactId: Long?,
        displayName: String?,
        photoUri: String?,
    ) {
        updateParticipantContact(threadId, address, contactId, displayName, photoUri)
    }

    override suspend fun rekeyAndMergeDuplicateThreads(): Int {
        return db.withTransaction {
            val all = threads.getAll()
            if (all.isEmpty()) return@withTransaction 0

            fun canonicalKey(thread: ThreadEntity): String {
                val parts = thread.normalized_address_key.split('\u001F').filter { it.isNotEmpty() }
                return if (parts.isEmpty()) {
                    PhoneNormalize.normalize(thread.normalized_address_key)
                } else {
                    PhoneNormalize.normalizedAddressKey(parts)
                }
            }

            val groups = all.groupBy { canonicalKey(it) }
            var removed = 0

            for ((canonical, group) in groups) {
                if (canonical.isEmpty()) continue
                val primary = group.maxBy { it.last_message_timestamp }
                for (dup in group) {
                    if (dup.id == primary.id) continue
                    messages.reassignThread(dup.id, primary.id)
                    val parts = participants.forThread(dup.id)
                    for (p in parts) {
                        participants.upsert(
                            p.copy(
                                thread_id = primary.id,
                                address = PhoneNormalize.normalize(p.address),
                            ),
                        )
                    }
                    participants.clearThread(dup.id)
                    threads.delete(dup.id)
                    removed++
                }
                // Refresh primary after merges
                val fresh = threads.getById(primary.id) ?: continue
                val primaryParts = participants.forThread(fresh.id)
                for (p in primaryParts) {
                    val n = PhoneNormalize.normalize(p.address)
                    if (n != p.address) {
                        participants.upsert(p.copy(address = n))
                    }
                }
                if (fresh.normalized_address_key != canonical) {
                    threads.update(fresh.copy(normalized_address_key = canonical))
                }
                recomputeThreadFolder(primary.id)
            }
            removed
        }
    }

    override suspend fun importHistoryBatch(rows: List<HistoryImportRow>): Int {
        if (rows.isEmpty()) return 0
        return db.withTransaction {
            // 1) Bulk skip already-imported provider ids / keys (chunk SQLite IN limits)
            val existingProvider = HashSet<Long>()
            val existingKeys = HashSet<String>()
            rows.map { it.providerSmsId }.chunked(SQLITE_MAX_VARS).forEach { chunk ->
                existingProvider.addAll(messages.existingProviderSmsIds(chunk))
            }
            rows.map { it.idempotencyKey }.chunked(SQLITE_MAX_VARS).forEach { chunk ->
                existingKeys.addAll(messages.existingIdempotencyKeys(chunk))
            }

            val toInsert = rows.filter {
                it.providerSmsId !in existingProvider && it.idempotencyKey !in existingKeys
            }
            if (toInsert.isEmpty()) return@withTransaction 0

            // 2) Preload threads for all address keys in this batch
            val byAddressKey = LinkedHashMap<String, MutableList<HistoryImportRow>>()
            for (row in toInsert) {
                val key = PhoneNormalize.normalizedAddressKey(listOf(row.address))
                byAddressKey.getOrPut(key) { mutableListOf() }.add(row)
            }
            val threadByKey = HashMap<String, ThreadEntity>()
            byAddressKey.keys.chunked(SQLITE_MAX_VARS).forEach { chunk ->
                threads.getByAddressKeys(chunk).forEach { threadByKey[it.normalized_address_key] = it }
            }

            // 3) Ensure threads + accumulate metadata (process newest-first so snippet stays correct)
            val messageEntities = ArrayList<MessageEntity>(toInsert.size)
            val touchedThreadIds = LinkedHashSet<Long>()

            for ((addressKey, group) in byAddressKey) {
                // group may be any order; compute aggregates
                val newest = group.maxBy { it.timestamp }
                val unreadInBatch = group.count { it.isInbound && !it.read }
                val lastInboundTs = group.filter { it.isInbound }.maxOfOrNull { it.timestamp } ?: 0L

                var thread = threadByKey[addressKey]
                if (thread == null) {
                    val id = threads.insert(
                        ThreadEntity(
                            provider_thread_id = newest.providerThreadId,
                            normalized_address_key = addressKey,
                            participant_count = 1,
                            is_group = false,
                            snippet = newest.body.take(120),
                            last_message_timestamp = newest.timestamp,
                            last_inbound_timestamp = lastInboundTs,
                            folder = Folder.INBOX.name,
                            unread_count = unreadInBatch,
                            display_name = newest.address,
                        ),
                    )
                    participants.upsert(
                        ThreadParticipantEntity(
                            thread_id = id,
                            address = PhoneNormalize.normalize(newest.address),
                        ),
                    )
                    thread = threads.getById(id)!!
                    threadByKey[addressKey] = thread
                } else {
                    threads.update(
                        thread.copy(
                            provider_thread_id = newest.providerThreadId ?: thread.provider_thread_id,
                            snippet = if (newest.timestamp >= thread.last_message_timestamp) {
                                newest.body.take(120)
                            } else {
                                thread.snippet
                            },
                            last_message_timestamp = maxOf(thread.last_message_timestamp, newest.timestamp),
                            last_inbound_timestamp = maxOf(thread.last_inbound_timestamp, lastInboundTs),
                            unread_count = thread.unread_count + unreadInBatch,
                        ),
                    )
                    thread = threads.getById(thread.id)!!
                    threadByKey[addressKey] = thread
                }

                val threadId = thread.id
                touchedThreadIds.add(threadId)

                for (row in group) {
                    messageEntities.add(
                        MessageEntity(
                            thread_id = threadId,
                            provider_sms_id = row.providerSmsId,
                            idempotency_key = row.idempotencyKey,
                            type = "SMS",
                            direction = if (row.isInbound) Direction.IN.name else Direction.OUT.name,
                            sender_address = if (row.isInbound) row.address else row.address,
                            body = row.body,
                            timestamp = row.timestamp,
                            subscription_id = row.subscriptionId,
                            status = if (row.isInbound) {
                                MessageStatus.RECEIVED.name
                            } else {
                                MessageStatus.SENT.name
                            },
                            read = row.read || !row.isInbound,
                            is_spam = false,
                            needs_provider_sync = false,
                        ),
                    )
                }
            }

            // 4) Bulk insert messages (IGNORE duplicates)
            messageEntities.chunked(BATCH_INSERT_SIZE).forEach { chunk ->
                messages.insertAllIgnore(chunk)
            }

            // 5) Attach imported reaction SMS to their targets
            for (threadId in touchedThreadIds) {
                linkReactionsInThread(threadId)
            }

            // 6) One folder recompute per affected thread (not per message)
            for (threadId in touchedThreadIds) {
                recomputeThreadFolder(threadId)
            }

            toInsert.size
        }
    }

    private suspend fun linkReactionsInThread(threadId: Long) {
        val all = messages.listForThread(threadId)
        for (m in all) {
            if (m.reaction_emoji != null) continue
            val parsed = ReactionParser.parse(m.body) ?: continue
            val targetId = findReactionTarget(threadId, parsed.targetBody)
            if (targetId == m.id) continue
            messages.update(
                m.copy(
                    reaction_emoji = parsed.emoji,
                    reaction_to_message_id = targetId,
                ),
            )
        }
    }

    override suspend fun backfillReactionsFromBodies(): Int {
        var marked = 0
        for (t in threads.getAll()) {
            val before = messages.listForThread(t.id).count { it.reaction_emoji != null }
            linkReactionsInThread(t.id)
            val after = messages.listForThread(t.id).count { it.reaction_emoji != null }
            marked += (after - before).coerceAtLeast(0)
            if (after != before) {
                recomputeThreadFolder(t.id)
            }
        }
        return marked
    }

    override suspend fun importMmsHistoryBatch(rows: List<HistoryMmsImportRow>): Int {
        if (rows.isEmpty()) return 0
        return db.withTransaction {
            val existingProvider = HashSet<Long>()
            val existingKeys = HashSet<String>()
            rows.map { it.providerMmsId }.chunked(SQLITE_MAX_VARS).forEach { chunk ->
                existingProvider.addAll(messages.existingProviderMmsIds(chunk))
            }
            rows.map { it.idempotencyKey }.chunked(SQLITE_MAX_VARS).forEach { chunk ->
                existingKeys.addAll(messages.existingIdempotencyKeys(chunk))
            }
            val toInsert = rows.filter {
                it.providerMmsId !in existingProvider && it.idempotencyKey !in existingKeys
            }
            if (toInsert.isEmpty()) return@withTransaction 0

            var inserted = 0
            for (row in toInsert) {
                val peers = row.recipients
                    .map { PhoneNormalize.normalize(it) }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .ifEmpty { listOf(PhoneNormalize.normalize(row.address)).filter { it.isNotEmpty() } }
                if (peers.isEmpty()) continue
                val addressKey = PhoneNormalize.normalizedAddressKey(peers)
                val display = if (peers.size > 1) peers.joinToString(", ") else peers.first()
                val threadId = ensureThread(
                    addressKey = addressKey,
                    address = peers.first(),
                    providerThreadId = row.providerThreadId,
                    displayName = display,
                    direction = if (row.isInbound) Direction.IN else Direction.OUT,
                    body = row.body.ifBlank { row.subject.orEmpty().ifBlank { "MMS" } },
                    timestamp = row.timestamp,
                    isSpam = false,
                    recipients = peers,
                    preferAddressKeyOverProvider = peers.size > 1,
                )
                val entity = MessageEntity(
                    thread_id = threadId,
                    provider_mms_id = row.providerMmsId,
                    idempotency_key = row.idempotencyKey,
                    type = "MMS",
                    direction = if (row.isInbound) Direction.IN.name else Direction.OUT.name,
                    sender_address = row.senderAddress.ifBlank { peers.first() },
                    body = row.body.ifBlank { row.subject.orEmpty().ifBlank { "(MMS)" } },
                    subject = row.subject,
                    timestamp = row.timestamp,
                    subscription_id = row.subscriptionId,
                    status = if (row.isInbound) MessageStatus.RECEIVED.name else MessageStatus.SENT.name,
                    read = row.read || !row.isInbound,
                    is_spam = false,
                    needs_provider_sync = false,
                )
                val id = try {
                    messages.insert(entity)
                } catch (_: Exception) {
                    continue
                }
                if (row.attachments.isNotEmpty()) {
                    attachments.insertAll(
                        row.attachments.map { a ->
                            AttachmentEntity(
                                message_id = id,
                                part_index = a.partIndex,
                                content_type = a.contentType,
                                file_name = a.fileName,
                                local_path = a.localPath,
                                size_bytes = a.sizeBytes,
                                provider_part_id = a.providerPartId,
                            )
                        },
                    )
                }
                recomputeThreadFolder(threadId)
                inserted++
            }
            inserted
        }
    }

    override suspend fun listAllAttachmentLocalPaths(): List<String> =
        attachments.allLocalPaths()

    override suspend fun listNeedingProviderSync(): List<Message> =
        messages.needingProviderSync().map { it.toModel() }

    override suspend fun listPlaceholderMms(): List<Message> =
        messages.listPlaceholderMms().map { it.toModel() }

    override suspend fun listRecentOneToOneInboundMms(sinceEpochMs: Long): List<Message> =
        messages.listRecentOneToOneInboundMms(sinceEpochMs).map { it.toModel() }

    override suspend fun replaceMessageBodyAndAttachments(
        messageId: Long,
        body: String,
        attachments: List<com.srwalter.sms.model.AttachmentDraft>,
    ) {
        val msg = messages.getById(messageId) ?: return
        // Drop old part files that are not reused
        val oldPaths = this.attachments.listForMessage(messageId).map { it.local_path }.toSet()
        val newPaths = attachments.map { it.localPath }.toSet()
        oldPaths.filter { it !in newPaths }.forEach { path ->
            runCatching { File(path).delete() }
        }
        this.attachments.deleteForMessage(messageId)
        if (attachments.isNotEmpty()) {
            this.attachments.insertAll(
                attachments.map { a ->
                    AttachmentEntity(
                        message_id = messageId,
                        part_index = a.partIndex,
                        content_type = a.contentType,
                        file_name = a.fileName,
                        local_path = a.localPath,
                        size_bytes = a.sizeBytes,
                        provider_part_id = a.providerPartId,
                    )
                },
            )
        }
        messages.update(msg.copy(body = body.ifBlank { msg.body }))
        recomputeThreadFolder(msg.thread_id)
    }

    override suspend fun rethreadMessage(
        messageId: Long,
        recipients: List<String>,
        providerThreadId: Long?,
    ): Long? {
        val msg = messages.getById(messageId) ?: return null
        val peers = recipients
            .map { PhoneNormalize.normalize(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (peers.isEmpty()) return msg.thread_id
        val addressKey = PhoneNormalize.normalizedAddressKey(peers)
        // Prefer an already-open conversation with this exact roster (group reply target).
        val existing = threads.getByAddressKey(addressKey)
            ?: providerThreadId?.let { threads.getByProviderThreadId(it) }
        val display = if (peers.size > 1) peers.joinToString(", ") else peers.first()
        val oldThreadId = msg.thread_id
        val newThreadId = if (existing != null) {
            ensureThread(
                addressKey = existing.normalized_address_key,
                address = peers.first(),
                providerThreadId = providerThreadId ?: existing.provider_thread_id,
                displayName = existing.display_name.ifBlank { display },
                direction = Direction.IN,
                body = msg.body,
                timestamp = msg.timestamp,
                isSpam = msg.is_spam,
                recipients = peers,
            )
        } else {
            ensureThread(
                addressKey = addressKey,
                address = peers.first(),
                providerThreadId = providerThreadId,
                displayName = display,
                direction = Direction.IN,
                body = msg.body,
                timestamp = msg.timestamp,
                isSpam = msg.is_spam,
                recipients = peers,
            )
        }
        if (newThreadId == oldThreadId) return oldThreadId
        messages.update(msg.copy(thread_id = newThreadId))
        recomputeThreadFolder(oldThreadId)
        recomputeThreadFolder(newThreadId)
        // Drop empty orphan thread
        if (messages.listForThread(oldThreadId).isEmpty()) {
            threads.delete(oldThreadId)
        }
        return newThreadId
    }

    private suspend fun ensureThread(
        addressKey: String,
        address: String,
        providerThreadId: Long?,
        displayName: String,
        direction: Direction,
        body: String,
        timestamp: Long,
        isSpam: Boolean,
        recipients: List<String> = emptyList(),
        /**
         * When true (group import), do not attach a multi-peer message onto an existing
         * 1:1 thread that only matches via provider_thread_id — rekey or create instead.
         */
        preferAddressKeyOverProvider: Boolean = false,
    ): Long {
        var existing = threads.getByAddressKey(addressKey)
        if (existing == null && providerThreadId != null) {
            val byProv = threads.getByProviderThreadId(providerThreadId)
            if (byProv != null) {
                if (preferAddressKeyOverProvider &&
                    recipients.size > 1 &&
                    byProv.normalized_address_key != addressKey
                ) {
                    // Upgrade a 1:1 provider-thread shell into the group key when free.
                    val conflict = threads.getByAddressKey(addressKey)
                    if (conflict != null) {
                        existing = conflict
                    } else {
                        threads.update(
                            byProv.copy(
                                normalized_address_key = addressKey,
                                is_group = true,
                                participant_count = maxOf(
                                    byProv.participant_count,
                                    recipients.size,
                                ),
                                display_name = if (byProv.custom_title.isNullOrBlank()) {
                                    displayName
                                } else {
                                    byProv.display_name
                                },
                            ),
                        )
                        existing = threads.getById(byProv.id)
                    }
                } else {
                    existing = byProv
                }
            }
        }
        val hit = existing
        if (hit != null) {
            val unreadBump = if (direction == Direction.IN) hit.unread_count + 1 else hit.unread_count
            val isGroup = hit.is_group || recipients.size > 1
            val newKey = if (
                preferAddressKeyOverProvider &&
                recipients.size > 1 &&
                hit.normalized_address_key != addressKey &&
                threads.getByAddressKey(addressKey) == null
            ) {
                addressKey
            } else {
                hit.normalized_address_key
            }
            threads.update(
                hit.copy(
                    provider_thread_id = providerThreadId ?: hit.provider_thread_id,
                    snippet = body.take(120),
                    last_message_timestamp = maxOf(hit.last_message_timestamp, timestamp),
                    last_inbound_timestamp = if (direction == Direction.IN) {
                        maxOf(hit.last_inbound_timestamp, timestamp)
                    } else {
                        hit.last_inbound_timestamp
                    },
                    unread_count = unreadBump,
                    is_group = isGroup,
                    participant_count = maxOf(hit.participant_count, recipients.size.coerceAtLeast(1)),
                    normalized_address_key = newKey,
                    display_name = if (hit.custom_title.isNullOrBlank() && isGroup && displayName.isNotBlank()) {
                        if (displayName.length >= hit.display_name.length) displayName else hit.display_name
                    } else {
                        hit.display_name
                    },
                ),
            )
            recipients.forEach { r ->
                upsertParticipantPreservingContact(hit.id, r)
            }
            return hit.id
        }

        val initialFolder = when {
            direction == Direction.IN && isSpam -> Folder.SPAM.name
            else -> Folder.INBOX.name
        }
        val isGroup = recipients.size > 1
        val id = threads.insert(
            ThreadEntity(
                provider_thread_id = providerThreadId,
                normalized_address_key = addressKey,
                participant_count = recipients.size.coerceAtLeast(1),
                is_group = isGroup,
                snippet = body.take(120),
                last_message_timestamp = timestamp,
                last_inbound_timestamp = if (direction == Direction.IN) timestamp else 0,
                folder = initialFolder,
                unread_count = if (direction == Direction.IN) 1 else 0,
                display_name = displayName,
            ),
        )
        val addrs = if (recipients.isNotEmpty()) recipients else listOf(address)
        addrs.forEach { r ->
            upsertParticipantPreservingContact(id, r)
        }
        return id
    }

    /** Insert/update roster row without clearing an existing ContactsContract link. */
    private suspend fun upsertParticipantPreservingContact(threadId: Long, address: String) {
        val norm = PhoneNormalize.normalize(address)
        if (norm.isEmpty()) return
        val existing = participants.forThread(threadId).find { it.address == norm }
        participants.upsert(
            ThreadParticipantEntity(
                thread_id = threadId,
                address = norm,
                contact_id = existing?.contact_id,
                display_name_cache = existing?.display_name_cache,
                photo_uri_cache = existing?.photo_uri_cache,
            ),
        )
    }

    suspend fun updateParticipantContact(
        threadId: Long,
        address: String,
        contactId: Long?,
        displayName: String?,
        photoUri: String? = null,
        recomputeFolder: Boolean = true,
    ) {
        participants.upsert(
            ThreadParticipantEntity(
                thread_id = threadId,
                address = PhoneNormalize.normalize(address),
                contact_id = contactId,
                display_name_cache = displayName,
                photo_uri_cache = photoUri,
            ),
        )
        val t = threads.getById(threadId) ?: return
        if (t.is_group) {
            val photo = participants.forThread(threadId)
                .firstOrNull { it.photo_uri_cache != null }?.photo_uri_cache
            if (!t.custom_title.isNullOrBlank()) {
                // User-renamed group: keep custom title, still refresh photo
                threads.update(t.copy(photo_uri = photo ?: t.photo_uri))
            } else {
                // Group title: join known names / addresses
                val parts = participants.forThread(threadId)
                val title = parts.joinToString(", ") { p ->
                    p.display_name_cache?.takeIf { it.isNotBlank() } ?: p.address
                }
                threads.update(t.copy(display_name = title.ifBlank { t.display_name }, photo_uri = photo))
            }
        } else {
            threads.update(
                t.copy(
                    display_name = displayName ?: t.display_name,
                    photo_uri = photoUri ?: t.photo_uri,
                ),
            )
        }
        if (recomputeFolder) {
            recomputeThreadFolder(threadId)
        }
    }

    override suspend fun reactToMessage(
        targetMessageId: Long,
        emoji: String,
    ): Message? {
        val target = messages.getById(targetMessageId)
            ?: return null
        // Don't allow reacting to another reaction row
        if (target.reaction_emoji != null) return null
        val threadId = target.thread_id
        val body = "$emoji to \"${ReactionParser.normalizeText(target.body)}\""
        val key = com.srwalter.sms.domain.Idempotency.smsKey(
            subscriptionId = -1,
            originatingAddress = target.sender_address,
            serviceCenter = null,
            timestampMillis = System.currentTimeMillis(),
            body = body,
            pduBlobSha256OrEmpty = "",
            format = "reaction",
        )
        val entity = MessageEntity(
            thread_id = threadId,
            idempotency_key = key,
            type = "SMS",
            direction = Direction.OUT.name,
            sender_address = target.sender_address,
            body = body,
            timestamp = System.currentTimeMillis(),
            subscription_id = -1,
            status = MessageStatus.SENDING.name,
            read = true,
            is_spam = false,
            needs_provider_sync = true,
            reaction_emoji = emoji,
            reaction_to_message_id = targetMessageId,
        )
        val id = messages.insert(entity)
        recomputeThreadFolder(threadId)
        return messages.getById(id)?.toModel()
    }

    override suspend fun refreshContactLinks(
        resolve: suspend (address: String) -> com.srwalter.sms.domain.ports.ResolvedContact?,
    ): Int {
        val all = threads.getAll()
        var updated = 0
        for (t in all) {
            var parts = participants.forThread(t.id)
            if (parts.isEmpty()) {
                // Bootstrap participants from the address key when missing
                val keys = t.normalized_address_key.split('\u001F').filter { it.isNotEmpty() }
                for (a in keys) {
                    upsertParticipantPreservingContact(t.id, a)
                }
                parts = participants.forThread(t.id)
            }
            var changed = false
            for (p in parts) {
                if (p.address.any { it.isLetter() }) continue
                val contact = resolve(p.address)
                if (contact == null) {
                    if (p.contact_id != null || p.display_name_cache != null || p.photo_uri_cache != null) {
                        participants.upsert(
                            p.copy(contact_id = null, display_name_cache = null, photo_uri_cache = null),
                        )
                        changed = true
                    }
                } else if (
                    p.contact_id != contact.contactId ||
                    p.display_name_cache != contact.displayName ||
                    p.photo_uri_cache != contact.photoUri
                ) {
                    participants.upsert(
                        p.copy(
                            contact_id = contact.contactId,
                            display_name_cache = contact.displayName,
                            photo_uri_cache = contact.photoUri,
                        ),
                    )
                    changed = true
                }
            }
            if (changed || t.is_group) {
                val fresh = participants.forThread(t.id)
                val photo = fresh.firstOrNull { it.photo_uri_cache != null }?.photo_uri_cache
                if (!t.custom_title.isNullOrBlank()) {
                    threads.update(t.copy(photo_uri = photo ?: t.photo_uri))
                } else {
                    val title = if (t.is_group) {
                        fresh.joinToString(", ") { p ->
                            p.display_name_cache?.takeIf { it.isNotBlank() } ?: p.address
                        }
                    } else {
                        fresh.firstOrNull { it.contact_id != null }?.display_name_cache
                            ?: fresh.firstOrNull()?.display_name_cache
                            ?: t.display_name
                    }
                    threads.update(
                        t.copy(
                            display_name = title.ifBlank { t.display_name },
                            photo_uri = photo,
                        ),
                    )
                }
                recomputeThreadFolder(t.id)
                updated++
            }
        }
        return updated
    }

    companion object {
        private const val TAG = "MessageRepository"
        private const val SQLITE_MAX_VARS = 500
        private const val BATCH_INSERT_SIZE = 200
    }
}
