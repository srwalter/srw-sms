package com.srwalter.sms.ui

/**
 * App-layer bridge so UI can schedule MMS retrieve (WorkManager) without depending on :telephony.
 * Immediate user-initiated download uses [com.srwalter.sms.domain.DownloadMmsUseCase] injected
 * into the ViewModel — do **not** inject that use case into this gateway (Hilt Nest/DI break).
 */
interface MmsDownloadGateway {
    fun enqueueDownload(pendingId: Long, force: Boolean = false)
    fun enqueueDownloads(pendingIds: List<Long>)
}
