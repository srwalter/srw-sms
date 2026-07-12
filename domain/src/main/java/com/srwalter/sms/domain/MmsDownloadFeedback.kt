package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MmsDownloadResult

/**
 * User-visible status text for MMS retrieve outcomes (UI + gateway).
 * Kept pure so it can be unit-tested without Android/Hilt.
 */
object MmsDownloadFeedback {
    fun format(result: MmsDownloadResult): String = when (result) {
        is MmsDownloadResult.Ok ->
            if (result.localPath.isNotBlank()) "Downloaded" else "Already downloaded"
        is MmsDownloadResult.WaitingForMobileData ->
            "Need mobile data: ${result.detail}"
        is MmsDownloadResult.NeedsUserConfirm ->
            "Needs confirmation: ${result.detail}"
        is MmsDownloadResult.Failed ->
            "Failed: ${result.detail}"
    }

    fun formatError(throwable: Throwable): String {
        val detail = throwable.message?.takeIf { it.isNotBlank() }
            ?: throwable::class.java.name.ifBlank { "unknown_error" }
        return "Error: $detail"
    }
}
