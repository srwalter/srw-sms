package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.model.MmsPendingStatus

/**
 * Orchestrate MMS retrieve (PR13) then ingest into Room/Telephony (PR14).
 */
class DownloadMmsUseCase(
    private val pendingRepository: MmsPendingRepository,
    private val transport: MmsTransport,
    private val featureFlags: MmsFeatureFlags,
    private val ingestDownloadedMms: IngestDownloadedMmsUseCase,
    private val maxAttempts: Int = 5,
) {
    suspend fun download(pendingId: Long, force: Boolean = false): MmsDownloadResult {
        if (!featureFlags.isMmsEnabled() && !force) {
            return MmsDownloadResult.Failed("mms_feature_disabled", retryable = false)
        }
        val pending = pendingRepository.getById(pendingId)
            ?: return MmsDownloadResult.Failed("not_found", retryable = false)

        // Already fully ingested
        if (pending.messageId != null && pending.status == MmsPendingStatus.DOWNLOADED) {
            val path = pending.localPath.orEmpty()
            return MmsDownloadResult.Ok(ByteArray(0), path)
        }

        val existingPath = pending.localPath
        if (pending.status == MmsPendingStatus.DOWNLOADED && !existingPath.isNullOrBlank()) {
            // PDU on disk but not ingested yet (or re-ingest)
            runCatching { ingestDownloadedMms.ingest(pendingId, localPath = existingPath) }
            return MmsDownloadResult.Ok(ByteArray(0), existingPath)
        }

        val expiry = pending.expiryEpochMs
        if (expiry != null &&
            expiry > 0 &&
            System.currentTimeMillis() > expiry
        ) {
            pendingRepository.markDownloadResult(
                id = pendingId,
                status = MmsPendingStatus.FAILED,
                detail = "expired",
                localPath = null,
                attempts = pending.attemptCount,
            )
            return MmsDownloadResult.Failed("expired", retryable = false)
        }

        pendingRepository.markDownloading(pendingId)
        val refreshed = pendingRepository.getById(pendingId) ?: pending
        // force (manual Download button) counts as user confirmation for roaming.
        val result = transport.download(refreshed, allowRoaming = force)

        when (result) {
            is MmsDownloadResult.Ok -> {
                pendingRepository.markDownloadResult(
                    id = pendingId,
                    status = MmsPendingStatus.DOWNLOADED,
                    detail = "retrieveconf_saved",
                    localPath = result.localPath,
                    attempts = refreshed.attemptCount,
                )
                // Parse + provider + Room + notify (best-effort; download already durable)
                runCatching {
                    ingestDownloadedMms.ingest(
                        pendingId = pendingId,
                        localPath = result.localPath,
                        pduBytes = result.bytes.takeIf { it.isNotEmpty() },
                    )
                }
            }
            is MmsDownloadResult.WaitingForMobileData -> {
                pendingRepository.markDownloadResult(
                    id = pendingId,
                    status = MmsPendingStatus.WAITING_FOR_MOBILE_DATA,
                    detail = result.detail,
                    localPath = null,
                    attempts = refreshed.attemptCount,
                )
            }
            is MmsDownloadResult.NeedsUserConfirm -> {
                pendingRepository.markDownloadResult(
                    id = pendingId,
                    status = MmsPendingStatus.PENDING,
                    detail = result.detail,
                    localPath = null,
                    attempts = refreshed.attemptCount,
                )
            }
            is MmsDownloadResult.Failed -> {
                val attempts = refreshed.attemptCount
                val terminal = !result.retryable || attempts >= maxAttempts
                pendingRepository.markDownloadResult(
                    id = pendingId,
                    status = if (terminal) MmsPendingStatus.FAILED else MmsPendingStatus.PENDING,
                    detail = result.detail,
                    localPath = null,
                    attempts = attempts,
                )
            }
        }
        return result
    }
}
