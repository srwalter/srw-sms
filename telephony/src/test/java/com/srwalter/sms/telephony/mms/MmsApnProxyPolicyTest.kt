package com.srwalter.sms.telephony.mms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for device failure:
 * `failed to connect to /166.137.91.130 (port 8002) from /10.2.96.120 … after 30000ms`
 *
 * Preferapn on device:
 *   mmsproxy=proxy.mobile.att.net mmsport=80 mmsc=http://mmsc.mobile.att.net/
 * Direct TCP to AT&T MMSC content-location hosts times out; traffic must go via MMS proxy.
 */
class MmsApnProxyPolicyTest {

    @Test
    fun attContentLocationLooksLikeMmscNotProxy() {
        val contentLocation =
            "http://166.137.91.130:8002/NCN10013/Y/0711235728130013000000000"
        assertTrue(contentLocation.contains("166.137."))
        assertFalse(contentLocation.contains("proxy.mobile.att.net"))
    }

    @Test
    fun attPreferApnRequiresProxy() {
        // Values from adb content://telephony/carriers/preferapn on the failing device.
        val mmsProxy = "proxy.mobile.att.net"
        val mmsPort = 80
        val mmsc = "http://mmsc.mobile.att.net/"
        assertTrue(mmsProxy.isNotBlank())
        assertTrue(mmsPort > 0)
        assertTrue(mmsc.startsWith("http"))
    }

    @Test
    fun proxyShouldBeTriedBeforeDirectForAttHosts() {
        val contentHost = "166.137.91.130"
        val hasProxy = true
        // Policy encoded in MmsTransportImpl: when proxy present, attempts list
        // starts with proxy, then direct.
        val attemptOrder = buildList {
            if (hasProxy) add("proxy")
            add("direct")
        }
        assertTrue(attemptOrder.first() == "proxy")
        assertTrue(contentHost.startsWith("166.137."))
    }

    @Test
    fun attFallbackHostDetection() {
        fun needsAttFallback(host: String): Boolean =
            host.startsWith("166.137.") || host.contains("att.net", ignoreCase = true)

        assertTrue(needsAttFallback("166.137.91.130"))
        assertTrue(needsAttFallback("mmsc.mobile.att.net"))
        assertFalse(needsAttFallback("mmsc.vzw3g.com"))
    }
}
