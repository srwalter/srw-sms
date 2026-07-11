package com.srwalter.sms.data

import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.data.db.MessageEntity
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.data.db.ThreadEntity
import com.srwalter.sms.data.db.ThreadParticipantEntity
import com.srwalter.sms.domain.FolderRouter
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class MessageRepositoryImpl(
    private val db: SrwSmsDatabase,
) : MessageRepository {

    private val threads = db.threadDao()
    private val participants = db.participantDao()
    private val messages = db.messageDao()

    override suspend fun findByIdempotencyKey(key: String): Message? =
        messages.findByIdempotencyKey(key)?.toModel()

    override suspend fun upsertInbound(msg: InboundMessageDraft): Message {
        val existing = messages.findByIdempotencyKey(msg.idempotencyKey)
        if (existing != null) return existing.toModel()

        val addressKey = PhoneNormalize.normalizedAddressKey(listOf(msg.address))
        val threadId = ensureThread(
            addressKey = addressKey,
            address = msg.address,
            providerThreadId = msg.providerThreadId,
            displayName = msg.address,
            direction = Direction.IN,
            body = msg.body,
            timestamp = msg.timestamp,
            isSpam = msg.isSpam,
        )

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
            is_spam = msg.isSpam,
            spam_matched_rule_id = msg.spamMatchedRuleId,
            needs_provider_sync = msg.needsProviderSync,
        )
        val id = messages.insert(entity)
        recomputeThreadFolder(threadId)
        return messages.getById(id)!!.toModel()
    }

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

    override suspend fun markRead(threadId: Long, read: Boolean) {
        messages.markThreadRead(threadId, read)
        val t = threads.getById(threadId) ?: return
        threads.update(t.copy(unread_count = if (read) 0 else t.unread_count))
    }

    override suspend fun deleteMessage(messageId: Long) {
        val msg = messages.getById(messageId) ?: return
        messages.delete(messageId)
        recomputeThreadFolder(msg.thread_id)
    }

    override suspend fun deleteThread(threadId: Long) {
        messages.deleteForThread(threadId)
        threads.delete(threadId)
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

    override suspend fun recomputeThreadFolder(threadId: Long) {
        val t = threads.getById(threadId) ?: return
        val parts = participants.forThread(threadId).map { it.toModel() }
        val msgs = messages.listForThread(threadId).map { it.toModel() }
        val override = t.folder_override?.let { Folder.valueOf(it) }
        val folder = FolderRouter.recomputeThreadFolder(override, parts, msgs)
        val latest = msgs.maxByOrNull { it.timestamp }
        val lastInbound = msgs.filter { it.direction == Direction.IN }.maxByOrNull { it.timestamp }
        val unread = msgs.count { it.direction == Direction.IN && !it.read }
        threads.update(
            t.copy(
                folder = folder.name,
                snippet = latest?.body?.take(120).orEmpty(),
                last_message_timestamp = latest?.timestamp ?: t.last_message_timestamp,
                last_inbound_timestamp = lastInbound?.timestamp ?: t.last_inbound_timestamp,
                unread_count = unread,
            ),
        )
    }

    override fun observeThreads(folder: Folder): Flow<List<ThreadSummary>> =
        threads.observeByFolder(folder.name).map { list -> list.map { it.toModel() } }

    override fun observeMessages(threadId: Long): Flow<List<Message>> =
        messages.observeForThread(threadId).map { list -> list.map { it.toModel() } }

    override suspend fun getThread(threadId: Long): ThreadSummary? =
        threads.getById(threadId)?.toModel()

    override suspend fun getMessage(messageId: Long): Message? =
        messages.getById(messageId)?.toModel()

    override suspend fun listMessagesForThread(threadId: Long): List<Message> =
        messages.listForThread(threadId).map { it.toModel() }

    override suspend fun linkContact(
        threadId: Long,
        address: String,
        contactId: Long?,
        displayName: String?,
        photoUri: String?,
    ) {
        updateParticipantContact(threadId, address, contactId, displayName, photoUri)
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
    ): Long {
        val existing = threads.getByAddressKey(addressKey)
            ?: providerThreadId?.let { threads.getByProviderThreadId(it) }
        if (existing != null) {
            val unreadBump = if (direction == Direction.IN) existing.unread_count + 1 else existing.unread_count
            threads.update(
                existing.copy(
                    provider_thread_id = providerThreadId ?: existing.provider_thread_id,
                    snippet = body.take(120),
                    last_message_timestamp = maxOf(existing.last_message_timestamp, timestamp),
                    last_inbound_timestamp = if (direction == Direction.IN) {
                        maxOf(existing.last_inbound_timestamp, timestamp)
                    } else {
                        existing.last_inbound_timestamp
                    },
                    unread_count = unreadBump,
                ),
            )
            return existing.id
        }

        val initialFolder = when {
            direction == Direction.IN && isSpam -> Folder.SPAM.name
            else -> Folder.INBOX.name
        }
        val id = threads.insert(
            ThreadEntity(
                provider_thread_id = providerThreadId,
                normalized_address_key = addressKey,
                participant_count = 1,
                is_group = false,
                snippet = body.take(120),
                last_message_timestamp = timestamp,
                last_inbound_timestamp = if (direction == Direction.IN) timestamp else 0,
                folder = initialFolder,
                unread_count = if (direction == Direction.IN) 1 else 0,
                display_name = displayName,
            ),
        )
        participants.upsert(
            ThreadParticipantEntity(
                thread_id = id,
                address = PhoneNormalize.normalize(address),
            ),
        )
        return id
    }

    suspend fun updateParticipantContact(
        threadId: Long,
        address: String,
        contactId: Long?,
        displayName: String?,
        photoUri: String? = null,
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
        if (displayName != null) {
            threads.update(t.copy(display_name = displayName))
        }
        recomputeThreadFolder(threadId)
    }
}
