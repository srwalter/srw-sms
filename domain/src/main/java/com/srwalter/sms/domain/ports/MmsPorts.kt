package com.srwalter.sms.domain.ports

import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.AttachmentDraft
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import kotlinx.coroutines.flow.Flow

interface MmsPendingRepository {
    suspend fun insert(pending: MmsPending): Long

    suspend fun findByTransactionId(transactionId: String): MmsPending?

    suspend fun findByContentLocation(url: String): MmsPending?

    fun observeAll(): Flow<List<MmsPending>>

    /** Incomplete notifications only (excludes fully ingested DOWNLOADED rows). */
    fun observeIncomplete(): Flow<List<MmsPending>>

    fun observePendingCount(): Flow<Int>

    suspend fun updateStatus(id: Long, status: MmsPendingStatus, detail: String? = null)

    suspend fun listByStatus(status: MmsPendingStatus): List<MmsPending>

    suspend fun getById(id: Long): MmsPending?

    suspend fun markDownloading(id: Long)

    suspend fun markDownloadResult(
        id: Long,
        status: MmsPendingStatus,
        detail: String?,
        localPath: String?,
        attempts: Int,
        messageId: Long? = null,
    )

    /** Remove a pending row after successful ingest into a conversation. */
    suspend fun delete(id: Long)
}

/** Parsed part from RetrieveConf before app-file write. */
data class ParsedMmsPart(
    val contentType: String,
    val name: String?,
    val data: ByteArray,
    val contentId: String? = null,
)

data class ParsedRetrieveConf(
    val fromAddress: String?,
    val subject: String?,
    val transactionId: String?,
    val parts: List<ParsedMmsPart>,
    /** To/Cc/Bcc addresses from PDU headers (may include self). */
    val toAddresses: List<String> = emptyList(),
)

interface MmsPduParser {
    fun parseRetrieveConf(bytes: ByteArray): ParsedRetrieveConf
}

data class MmsProviderInsertResult(
    val providerMmsId: Long?,
    val providerThreadId: Long?,
    val partIds: List<Long>,
    val success: Boolean,
    val errorMessage: String? = null,
)

interface TelephonyMmsWriter {
    suspend fun insertInbox(
        address: String,
        subject: String?,
        body: String,
        timestampMs: Long,
        subscriptionId: Int,
        parts: List<AttachmentDraft>,
        /** Remote participants for group thread id (sender + others, no self). */
        recipients: List<String> = emptyList(),
    ): MmsProviderInsertResult

    suspend fun insertOutbox(
        recipients: List<String>,
        subject: String?,
        body: String,
        timestampMs: Long,
        subscriptionId: Int,
        parts: List<AttachmentDraft>,
    ): MmsProviderInsertResult
}

data class MmsSendRequest(
    val recipients: List<String>,
    val subject: String?,
    val body: String,
    val parts: List<AttachmentDraft>,
    val subscriptionId: Int = -1,
    /** Room message id for status updates. */
    val messageId: Long = 0,
    /** Provider outbox URI path id when pre-inserted. */
    val providerMmsId: Long? = null,
)

sealed class MmsSendResult {
    data class Ok(val providerMmsId: Long?) : MmsSendResult()
    data class WaitingForMobileData(val detail: String) : MmsSendResult()
    data class Failed(val detail: String, val retryable: Boolean) : MmsSendResult()
}

/** Soft-fail NotifyResp / AcknowledgeInd after successful retrieve. */
interface MmsAckSender {
    suspend fun sendNotifyResp(
        contentLocation: String,
        transactionId: String,
        subscriptionId: Int,
    ): Boolean
}

/** Write decoded parts to app-private files/mms/. */
interface MmsPartFileWriter {
    fun writeParts(parts: List<ParsedMmsPart>): List<AttachmentDraft>
}

interface MmsFeatureFlags {
    fun isMmsEnabled(): Boolean

    suspend fun setMmsEnabled(enabled: Boolean)

    fun observeMmsEnabled(): Flow<Boolean>
}

data class ParsedMmsNotification(
    val transactionId: String,
    val contentLocation: String,
    val fromAddress: String?,
    val subject: String?,
    val expiryEpochMs: Long?,
    val sizeBytes: Long?,
    val rawPduSha256: String,
)

data class MmsApnInfo(
    val mmsc: String?,
    val proxyHost: String?,
    val proxyPort: Int?,
    val user: String?,
    val password: String?,
    val apnName: String?,
)

sealed class MmsDownloadResult {
    data class Ok(val bytes: ByteArray, val localPath: String) : MmsDownloadResult()
    data class WaitingForMobileData(val detail: String) : MmsDownloadResult()
    data class NeedsUserConfirm(val detail: String) : MmsDownloadResult()
    data class Failed(val detail: String, val retryable: Boolean) : MmsDownloadResult()
}

interface MmsTransport {
    /**
     * @param allowRoaming when true (user tapped Download), skip the roaming confirm gate.
     */
    suspend fun download(pending: MmsPending, allowRoaming: Boolean = false): MmsDownloadResult

    suspend fun send(request: MmsSendRequest): MmsSendResult
}
