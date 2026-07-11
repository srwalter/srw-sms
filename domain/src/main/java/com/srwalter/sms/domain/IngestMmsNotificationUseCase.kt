package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.ParsedMmsNotification
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus

data class IngestMmsResult(
    val pendingId: Long?,
    val accepted: Boolean,
    val reason: String,
    val scheduleDownload: Boolean,
)

/**
 * Persist MMS NotificationInd after URL policy check (PR12 — no download yet).
 */
class IngestMmsNotificationUseCase(
    private val pendingRepository: MmsPendingRepository,
    private val featureFlags: MmsFeatureFlags,
) {
    suspend fun ingest(
        parsed: ParsedMmsNotification,
        subscriptionId: Int,
        receivedAtEpochMs: Long = System.currentTimeMillis(),
    ): IngestMmsResult {
        val policy = MmsContentLocationPolicy.validate(parsed.contentLocation)
        if (!policy.allowed) {
            return IngestMmsResult(
                pendingId = null,
                accepted = false,
                reason = "url_rejected:${policy.reason}",
                scheduleDownload = false,
            )
        }

        pendingRepository.findByTransactionId(parsed.transactionId)?.let {
            return IngestMmsResult(it.id, accepted = true, reason = "duplicate_transaction", scheduleDownload = false)
        }
        pendingRepository.findByContentLocation(parsed.contentLocation)?.let {
            return IngestMmsResult(it.id, accepted = true, reason = "duplicate_location", scheduleDownload = false)
        }

        val enabled = featureFlags.isMmsEnabled()
        val status = if (enabled) MmsPendingStatus.PENDING else MmsPendingStatus.DISABLED
        val id = pendingRepository.insert(
            MmsPending(
                transactionId = parsed.transactionId,
                contentLocation = parsed.contentLocation,
                fromAddress = parsed.fromAddress,
                subject = parsed.subject,
                expiryEpochMs = parsed.expiryEpochMs,
                sizeBytes = parsed.sizeBytes,
                subscriptionId = subscriptionId,
                status = status,
                statusDetail = if (enabled) null else "mms_feature_disabled",
                receivedAtEpochMs = receivedAtEpochMs,
                rawPduSha256 = parsed.rawPduSha256,
            ),
        )

        return IngestMmsResult(
            pendingId = id,
            accepted = true,
            reason = if (enabled) "pending_download" else "stored_disabled",
            scheduleDownload = enabled,
        )
    }
}
