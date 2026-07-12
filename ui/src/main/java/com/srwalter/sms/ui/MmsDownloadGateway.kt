package com.srwalter.sms.ui

/**
 * App-layer bridge so UI can schedule / run MMS retrieve without depending on :telephony.
 */
interface MmsDownloadGateway {
    fun enqueueDownload(pendingId: Long, force: Boolean = false)
    fun enqueueDownloads(pendingIds: List<Long>)

    /**
     * Run retrieve immediately on the calling coroutine (for the Download button).
     * Returns a short user-visible status string.
     */
    suspend fun downloadNow(pendingId: Long, force: Boolean = true): String
}
