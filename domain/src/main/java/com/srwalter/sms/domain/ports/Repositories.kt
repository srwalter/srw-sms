package com.srwalter.sms.domain.ports

import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.SpamRule
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.flow.Flow

interface MessageRepository {
    suspend fun findByIdempotencyKey(key: String): Message?

    suspend fun upsertInbound(msg: InboundMessageDraft): Message

    suspend fun upsertOutbound(msg: OutboundMessageDraft): Message

    suspend fun markRead(threadId: Long, read: Boolean)

    suspend fun deleteMessage(messageId: Long)

    suspend fun deleteThread(threadId: Long)

    suspend fun setFolderOverride(threadId: Long, folder: Folder?)

    suspend fun recomputeThreadFolder(threadId: Long)

    fun observeThreads(folder: Folder): Flow<List<ThreadSummary>>

    fun observeMessages(threadId: Long): Flow<List<Message>>

    suspend fun getThread(threadId: Long): ThreadSummary?

    suspend fun getMessage(messageId: Long): Message?

    suspend fun listMessagesForThread(threadId: Long): List<Message>

    suspend fun linkContact(
        threadId: Long,
        address: String,
        contactId: Long?,
        displayName: String?,
        photoUri: String? = null,
    )
}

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

interface ContactRepository {
    suspend fun resolve(address: String): ResolvedContact?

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
