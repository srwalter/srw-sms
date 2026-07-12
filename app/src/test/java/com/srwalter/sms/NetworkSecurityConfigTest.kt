package com.srwalter.sms

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression for device error:
 * "Cleartext HTTP traffic to 166.137.91.130 not permitted"
 *
 * Carrier MMSC retrieve URLs are plain HTTP on the MMS APN. Android 9+ blocks
 * cleartext unless the app opts in via network security config / usesCleartextTraffic.
 */
class NetworkSecurityConfigTest {

    @Test
    fun networkSecurityConfigPermitsCleartext() {
        val file = File("src/main/res/xml/network_security_config.xml")
        assertTrue("missing ${file.absolutePath}", file.isFile)
        val text = file.readText()
        assertTrue(
            "base-config must set cleartextTrafficPermitted=true for MMSC HTTP",
            text.contains("cleartextTrafficPermitted=\"true\""),
        )
    }

    @Test
    fun manifestOptsIntoCleartextAndNetworkSecurityConfig() {
        val manifest = File("src/main/AndroidManifest.xml")
        assertTrue(manifest.isFile)
        val text = manifest.readText()
        assertTrue(
            "application must declare usesCleartextTraffic=true",
            text.contains("android:usesCleartextTraffic=\"true\""),
        )
        assertTrue(
            "application must reference networkSecurityConfig",
            text.contains("android:networkSecurityConfig=\"@xml/network_security_config\""),
        )
    }

    @Test
    fun sampleCarrierMmscUrlIsHttp() {
        // Mirrors the content-location from the failing device notification.
        val url = "http://166.137.91.130:8002/NCN10013/Y/0711235728130013000000000"
        assertTrue(url.startsWith("http://"))
        assertTrue(!url.startsWith("https://"))
    }
}
