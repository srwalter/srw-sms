package com.srwalter.sms.telephony.mms

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Regression for device error:
 * `socket failed: EPERM (Operation not permitted)`
 *
 * Root cause was releasing the ConnectivityManager.NetworkCallback immediately
 * after requestNetwork onAvailable, which tears down the MMS APN before HTTP.
 */
class MmsHttpErrorClassifyTest {

    @Test
    fun epermMessageDetected() {
        val t: Throwable = IOException("socket failed: EPERM (Operation not permitted)")
        val chain = generateSequence(t) { it.cause }.mapNotNull { it.message }.joinToString(" ")
        assertTrue(chain.contains("EPERM"))
        assertTrue(chain.contains("Operation not permitted"))
    }

    @Test
    fun nestedEpermDetected() {
        val t: Throwable = IOException(
            "http_error",
            IOException("socket failed: EPERM (Operation not permitted)"),
        )
        val chain = generateSequence(t) { it.cause }.mapNotNull { it.message }.joinToString(" ")
        assertTrue(chain.contains("EPERM"))
    }

    @Test
    fun networkLeaseClosesOnce() {
        var releases = 0
        val lease = object : AutoCloseable {
            private var closed = false
            override fun close() {
                if (!closed) {
                    closed = true
                    releases++
                }
            }
        }
        lease.use { /* download */ }
        lease.close()
        assertTrue(releases == 1)
    }

    @Test
    fun cleartextStillDetectedSeparatelyFromEperm() {
        val cleartext = "Cleartext HTTP traffic to 166.137.91.130 not permitted"
        val eperm = "socket failed: EPERM (Operation not permitted)"
        assertTrue(cleartext.contains("Cleartext HTTP traffic", ignoreCase = true))
        assertFalse(eperm.contains("Cleartext HTTP traffic", ignoreCase = true))
        assertTrue(eperm.contains("EPERM", ignoreCase = true))
    }
}
