package com.srwalter.sms.domain.ports

import com.srwalter.sms.domain.FolderNotificationConfig
import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.InboundMmsDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.OutboundMmsDraft
import com.srwalter.sms.model.Participant
import com.srwalter.sms.model.SpamRule
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.flow.Flow

interface MessageRepository {
    suspend fun findByIdempotencyKey(key: String): Message?

    suspend fun upsertInbound(msg: InboundMessageDraft): Message

    suspend fun upsertInboundMms(msg: InboundMmsDraft): Message

    suspend fun upsertOutbound(msg: OutboundMessageDraft): Message

    suspend fun upsertOutboundMms(msg: OutboundMmsDraft): Message

    suspend fun updateMessageStatus(
        messageId: Long,
        status: MessageStatus,
        providerMmsId: Long? = null,
    )

    fun observeAttachmentsForThread(threadId: Long): Flow<List<Attachment>>

    suspend fun listAttachments(messageId: Long): List<Attachment>

    suspend fun markRead(threadId: Long, read: Boolean)

    suspend fun markMessageRead(messageId: Long, read: Boolean)

    suspend fun deleteMessage(messageId: Long)

    /** Delete all conversations in [folder]. */
    suspend fun deleteAllThreads(folder: Folder)

    suspend fun deleteThread(threadId: Long)

    suspend fun setFolderOverride(threadId: Long, folder: Folder?)

    /**
     * Set or clear a user-chosen group chat title.
     * @param title blank/null clears the custom title and restores auto roster title.
     */
    suspend fun setThreadCustomTitle(threadId: Long, title: String?)

    suspend fun recomputeThreadFolder(threadId: Long)

    /**
     * Snooze notifications for [threadId] until [untilEpochMillis].
     * Pass null or 0 to clear an active snooze.
     */
    suspend fun setSnooze(threadId: Long, untilEpochMillis: Long?)

    fun observeThreads(folder: Folder): Flow<List<ThreadSummary>>

    fun observeMessages(threadId: Long): Flow<List<Message>>

    suspend fun getThread(threadId: Long): ThreadSummary?

    suspend fun getThreadByAddressKey(normalizedAddressKey: String): ThreadSummary?

    /** All participants (members) of a thread, with contact info when available. */
    suspend fun getParticipants(threadId: Long): List<Participant>

    suspend fun getMessage(messageId: Long): Message?

    suspend fun listMessagesForThread(threadId: Long): List<Message>

    suspend fun linkContact(
        threadId: Long,
        address: String,
        contactId: Long?,
        displayName: String?,
        photoUri: String? = null,
    )

    /**
     * High-throughput history import: insert many SMS rows in one or few DB transactions.
     * Skips rows already present (by provider id / idempotency key). Defers folder recompute
     * to once per affected thread. Returns number of newly inserted messages.
     */
    suspend fun importHistoryBatch(rows: List<HistoryImportRow>): Int

    /**
     * Bulk import MMS rows (provider + local part files already prepared).
     * @return number of newly inserted messages
     */
    suspend fun importMmsHistoryBatch(rows: List<HistoryMmsImportRow>): Int

    /**
     * Re-normalize thread address keys and merge threads that are the same contact
     * under different number formats (e.g. `5022656502` vs `+15022656502`).
     * @return number of threads removed by merging
     */
    suspend fun rekeyAndMergeDuplicateThreads(): Int

    /**
     * Re-resolve contacts for all threads (titles, photos, folder). Used when
     * ContactsContract changes or READ_CONTACTS is granted.
     */
    suspend fun refreshContactLinks(resolve: suspend (address: String) -> ResolvedContact?): Int

    /** All attachment local paths (for orphan GC). */
    suspend fun listAllAttachmentLocalPaths(): List<String>

    /** Messages still needing a provider dual-write. */
    suspend fun listNeedingProviderSync(): List<Message>

    /**
     * MMS rows whose body is only a placeholder (failed part parse). Used to re-attach
     * media after re-parsing a saved RetrieveConf PDU.
     */
    suspend fun listPlaceholderMms(): List<Message>

    /** Inbound MMS on non-group threads (candidates for group re-thread). */
    suspend fun listRecentOneToOneInboundMms(sinceEpochMs: Long): List<Message>

    /**
     * Replace body + attachments for a message (repair path after improved PDU parse).
     */
    suspend fun replaceMessageBodyAndAttachments(
        messageId: Long,
        body: String,
        attachments: List<com.srwalter.sms.model.AttachmentDraft>,
    )

    /**
     * Move a message onto the thread identified by [recipients] (group re-thread repair).
     * @return new thread id
     */
    suspend fun rethreadMessage(
        messageId: Long,
        recipients: List<String>,
        providerThreadId: Long? = null,
    ): Long?

    /**
     * Scan existing message bodies for reaction SMS and attach emoji → target.
     * Safe to call repeatedly (skips rows that already have [reactionEmoji]).
     * @return number of messages marked as reactions
     */
    suspend fun backfillReactionsFromBodies(): Int

    /**
     * Create a local outbound reaction row for [targetMessageId] with the given [emoji].
     * The returned [Message] is stored in Room before the actual SMS send completes;
     * its status is updated by the caller after the telephony send result arrives.
     * Returns null if the target message does not exist or is itself a reaction.
     */
    suspend fun reactToMessage(
        targetMessageId: Long,
        emoji: String,
    ): Message?
}

/**
 * One provider SMS row for bulk import (no live dual-write).
 */
data class HistoryImportRow(
    val providerSmsId: Long,
    val address: String,
    val body: String,
    val timestamp: Long,
    val isInbound: Boolean,
    val providerThreadId: Long?,
    val subscriptionId: Int,
    val read: Boolean,
    val idempotencyKey: String,
)

/**
 * One provider MMS row for bulk import (PR16). Parts are already on disk under files/mms/.
 */
data class HistoryMmsImportRow(
    val providerMmsId: Long,
    /** Primary address for display / 1:1 fallback (sender or first peer). */
    val address: String,
    val senderAddress: String,
    val body: String,
    val subject: String?,
    val timestamp: Long,
    val isInbound: Boolean,
    val providerThreadId: Long?,
    val subscriptionId: Int,
    val read: Boolean,
    val idempotencyKey: String,
    val attachments: List<com.srwalter.sms.model.AttachmentDraft> = emptyList(),
    /**
     * Remote participants for thread keying (group roster, self excluded when known).
     * Empty → treat as 1:1 using [address].
     */
    val recipients: List<String> = emptyList(),
)

interface SpamRuleRepository {
    fun observeRules(): Flow<List<SpamRule>>

    suspend fun getEnabledRulesOrdered(): List<SpamRule>

    suspend fun save(rule: SpamRule): SaveRuleResult

    suspend fun delete(ruleId: Long)

    suspend fun reorder(ids: List<Long>)
}

sealed class SaveRuleResult {
    data class Ok(val rule: SpamRule) : SaveRuleResult()

    data class Error(val message: String) : SaveRuleResult()
}

data class ResolvedContact(
    val contactId: Long,
    val displayName: String?,
    val photoUri: String? = null,
)

/** Address-book hit for compose "To" autocomplete. */
data class ContactSuggestion(
    val contactId: Long,
    val displayName: String,
    val number: String,
    val typeLabel: String? = null,
)

interface ContactRepository {
    suspend fun resolve(address: String): ResolvedContact?

    /**
     * Prefix search by contact name or phone number for compose autocomplete.
     * Empty when query blank or READ_CONTACTS denied.
     */
    suspend fun search(query: String, limit: Int = 12): List<ContactSuggestion>

    fun observeContactLinkage(): Flow<Unit>
}

data class ProviderInsertResult(
    val providerSmsId: Long?,
    val providerThreadId: Long?,
    val success: Boolean,
    val errorMessage: String? = null,
)

interface TelephonySmsWriter {
    suspend fun insertInbox(
        address: String,
        body: String,
        timestamp: Long,
        subscriptionId: Int,
    ): ProviderInsertResult

    suspend fun insertSent(
        address: String,
        body: String,
        timestamp: Long,
        subscriptionId: Int,
    ): ProviderInsertResult

    suspend fun markRead(providerSmsId: Long, read: Boolean)

    suspend fun delete(providerSmsId: Long): Boolean
}

interface SmsRoleController {
    fun isDefaultSms(): Boolean

    /** Null if role request is not available on this device. */
    fun createRequestRoleIntent(): Any?
}

interface Notifier {
    fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder)

    fun cancelThread(threadId: Long)
}

data class SubInfo(
    val subscriptionId: Int,
    val displayName: String,
    val number: String? = null,
)

interface SubscriptionRepository {
    fun defaultSmsSubscriptionId(): Int

    fun activeSubscriptions(): List<SubInfo>
}

interface RateLimitStore {
    /**
     * Atomically check-and-update last alert elapsed time for [key].
     * Returns true if notification sound/heads-up is allowed.
     */
    suspend fun tryAcquire(key: String, minIntervalMs: Long, nowElapsedMs: Long): Boolean

    suspend fun lastAlertElapsed(key: String): Long?
}

/** One entry per message whose notification was deferred by rate limiting. */
data class PendingNotification(
    val id: Long,
    val threadId: Long,
    val folderName: String,
)

/** Persistence layer for the pending-notification queue (survives process death). */
interface PendingNotificationRepository {
    suspend fun enqueue(threadId: Long, folderName: String): Long
    suspend fun getAll(): List<PendingNotification>
    suspend fun deleteByIds(ids: List<Long>)
}

/**
 * Persisted per-folder notification / rate-limit preferences.
 */
interface NotificationPrefsRepository {
    fun observeConfigs(): Flow<Map<Folder, FolderNotificationConfig>>

    suspend fun getConfigs(): Map<Folder, FolderNotificationConfig>

    suspend fun saveFolder(config: FolderNotificationConfig)
}
