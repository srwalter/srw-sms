package com.srwalter.sms.model

enum class MmsPendingStatus {
    /** Stored; download not started (or MMS feature off). */
    PENDING,
    /** Waiting for mobile data / MMS network. */
    WAITING_FOR_MOBILE_DATA,
    /** Download in progress. */
    DOWNLOADING,
    /** Retrieved successfully (parts available). */
    DOWNLOADED,
    /** Permanent or exhausted failure. */
    FAILED,
    /** Feature disabled — kept for display only. */
    DISABLED,
}

data class MmsPending(
    val id: Long = 0,
    val transactionId: String,
    val contentLocation: String,
    val fromAddress: String?,
    val subject: String?,
    val expiryEpochMs: Long?,
    val sizeBytes: Long?,
    val subscriptionId: Int,
    val status: MmsPendingStatus,
    val statusDetail: String? = null,
    val receivedAtEpochMs: Long,
    val rawPduSha256: String? = null,
    /** App-private path to raw RetrieveConf PDU when DOWNLOADED. */
    val localPath: String? = null,
    val attemptCount: Int = 0,
    /** Room message id after successful ingest (PR14). */
    val messageId: Long? = null,
)

/** App-private MMS part stored under files/mms/. */
data class Attachment(
    val id: Long = 0,
    val messageId: Long,
    val partIndex: Int,
    val contentType: String,
    val fileName: String,
    val localPath: String,
    val sizeBytes: Long,
    val providerPartId: Long? = null,
)
