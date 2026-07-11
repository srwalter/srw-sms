package com.srwalter.sms.domain

import java.net.URI

/**
 * Security policy for MMS NotificationInd content-location URLs (PLAN.md).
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
            return Result(false, "missing_host")
        }

        // Soft guards against obvious non-carrier targets (not a full SSRF firewall).
        if (host == "localhost" || host.endsWith(".localhost") || host == "0.0.0.0") {
            return Result(false, "blocked_host")
        }
        if (host.startsWith("127.") || host.startsWith("10.") || host.startsWith("192.168.")) {
            return Result(false, "private_ipv4")
        }
        if (host.startsWith("169.254.")) {
            return Result(false, "link_local")
        }
        // IPv6 loopback / ULA / link-local
        if (host == "::1" || host.startsWith("fc") || host.startsWith("fd") || host.startsWith("fe80")) {
            return Result(false, "blocked_ipv6")
        }

        return Result(true)
    }
}
