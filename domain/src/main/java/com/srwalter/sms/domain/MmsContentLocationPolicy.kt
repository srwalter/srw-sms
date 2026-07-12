package com.srwalter.sms.domain

import java.net.URI

/**
 * Security policy for MMS NotificationInd content-location URLs (PLAN.md).
 *
 * Carrier MMSC URLs often use private/link-local-style hosts that are only
 * reachable on the MMS APN — do **not** block RFC1918 addresses.
 */
object MmsContentLocationPolicy {

    data class Result(val allowed: Boolean, val reason: String? = null)

    fun validate(rawUrl: String): Result {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return Result(false, "empty_url")

        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return Result(false, "malformed_uri")
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return Result(false, "scheme_not_allowed:$scheme")
        }

        val host = uri.host?.lowercase()
        if (host.isNullOrBlank()) {
            // Some carriers use non-standard hosts; still allow if scheme+path present
            if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                return Result(true)
            }
            return Result(false, "missing_host")
        }

        // Only block clear non-carrier local abuse targets (not RFC1918 — MMSC often private).
        if (host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0") {
            return Result(false, "blocked_host")
        }
        if (host == "127.0.0.1" || host == "::1") {
            return Result(false, "loopback")
        }

        return Result(true)
    }
}
