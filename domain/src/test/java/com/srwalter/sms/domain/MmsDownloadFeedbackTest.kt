package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MmsDownloadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: feedback mapping must stay pure and complete so the Download button
 * can surface transport failures without depending on broken Hilt wiring.
 */
class MmsDownloadFeedbackTest {

    @Test
    fun formatsOkWithPath() {
        assertEquals(
            "Downloaded",
            MmsDownloadFeedback.format(MmsDownloadResult.Ok(byteArrayOf(1), "/data/mms/1/retrieveconf.bin")),
        )
    }

    @Test
    fun formatsOkEmptyPathAsAlreadyDownloaded() {
        assertEquals(
            "Already downloaded",
            MmsDownloadFeedback.format(MmsDownloadResult.Ok(ByteArray(0), "")),
        )
    }

    @Test
    fun formatsWaitingForMobileData() {
        assertEquals(
            "Need mobile data: no_mms_network",
            MmsDownloadFeedback.format(MmsDownloadResult.WaitingForMobileData("no_mms_network")),
        )
    }

    @Test
    fun formatsNeedsUserConfirm() {
        assertEquals(
            "Needs confirmation: roaming_confirm_required",
            MmsDownloadFeedback.format(MmsDownloadResult.NeedsUserConfirm("roaming_confirm_required")),
        )
    }

    @Test
    fun formatsFailed() {
        assertEquals(
            "Failed: http_400",
            MmsDownloadFeedback.format(MmsDownloadResult.Failed("http_400", retryable = true)),
        )
    }

    @Test
    fun formatsInternetPermissionDeniedHelpfully() {
        val msg = MmsDownloadFeedback.format(
            MmsDownloadResult.Failed(
                "internet_permission_denied: enable Network/Internet for srw-sms in system Settings → Apps",
                retryable = false,
            ),
        )
        assertTrue(msg.contains("Network permission", ignoreCase = true))
        assertTrue(msg.contains("Settings", ignoreCase = true))
    }

    @Test
    fun formatsEpermWithVpnHint() {
        val msg = MmsDownloadFeedback.format(
            MmsDownloadResult.Failed(
                "socket_eperm: disable VPN and retry (and ensure Network/Internet permission is on)",
                retryable = true,
            ),
        )
        assertTrue(msg.contains("VPN", ignoreCase = true))
    }

    /**
     * Device regression: INTERNET granted=false → socket EPERM on MMSC HTTP.
     * Screenshot signal-2026-07-11-20-10-13 showed raw "socket failed: EPERM".
     */
    @Test
    fun formatsRawEpermAsActionable() {
        val msg = MmsDownloadFeedback.formatFailed(
            "socket_eperm: enable Network/Internet permission for this app, mobile data on, retry",
        )
        assertTrue(msg.contains("Network permission") || msg.contains("Socket blocked"))
    }

    @Test
    fun formatsThrowableWithMessage() {
        assertEquals(
            "Error: boom",
            MmsDownloadFeedback.formatError(RuntimeException("boom")),
        )
    }

    @Test
    fun formatsThrowableWithoutMessageUsesClassName() {
        class NamedBoom : RuntimeException()
        val msg = MmsDownloadFeedback.formatError(NamedBoom())
        assertEquals("Error: ${NamedBoom::class.java.name}", msg)
    }

    /**
     * Documents the failure mode from the device screenshot: when Hilt cannot resolve
     * DownloadMmsUseCase into a gateway, the ViewModel must still format the exception
     * rather than crash the process.
     */
    @Test
    fun formatsNoStaticMethodNestAccessorStyleError() {
        val t = NoSuchMethodError(
            "No static method -\$Nest\$getprovideDownloadMmsUseCaseProvider(" +
                "Lcom/srwalter/sms/DaggerSrwSmsApp_HiltComponents_SingletonC\$SingletonCImpl;)" +
                "Ldagger/internal/Provider; in class " +
                "Lcom/srwalter/sms/DaggerSrwSmsApp_HiltComponents_SingletonC\$SingletonCImpl;",
        )
        val formatted = MmsDownloadFeedback.formatError(t)
        assertTrue(formatted.startsWith("Error: "))
        assertTrue(formatted.contains("Nest\$getprovideDownloadMmsUseCaseProvider") || formatted.contains("No static method"))
    }
}
