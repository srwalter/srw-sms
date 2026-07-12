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
        is MmsDownloadResult.Failed -> formatFailed(result.detail)
    }

    fun formatFailed(detail: String): String = when {
        detail.startsWith("internet_permission_denied") ->
            "Network permission off — Settings → Apps → srw-sms → enable Network/Internet"
        detail.startsWith("socket_eperm") && detail.contains("VPN", ignoreCase = true) ->
            "Blocked by VPN/permission — disable VPN, enable Network permission, retry"
        detail.startsWith("socket_eperm") ->
            "Socket blocked — enable Network permission + mobile data, disable VPN, retry"
        detail.startsWith("cleartext_blocked") ->
            "HTTP blocked by OS cleartext policy"
        else -> "Failed: $detail"
    }

    fun formatError(throwable: Throwable): String {
        val detail = throwable.message?.takeIf { it.isNotBlank() }
            ?: throwable::class.java.name.ifBlank { "unknown_error" }
        return "Error: $detail"
    }
}
