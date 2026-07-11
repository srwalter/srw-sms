package com.srwalter.sms.ui

/**
 * App-layer bridge so UI can schedule MMS retrieve without depending on :telephony.
 */
interface MmsDownloadGateway {
    fun enqueueDownload(pendingId: Long, force: Boolean = false)
    fun enqueueDownloads(pendingIds: List<Long>)
}
