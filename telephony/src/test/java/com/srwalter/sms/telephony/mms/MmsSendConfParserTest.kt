package com.srwalter.sms.telephony.mms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: local UI showed "sent" when MMSC rejected or returned ambiguous body.
 * We only accept empty body (some carriers) or explicit Response-Status Ok (0x80).
 */
class MmsSendConfParserTest {

    @Test
    fun emptyBodyAcceptedAfterHttpSuccess() {
        assertTrue(MmsSendConfParser.isAccepted(ByteArray(0)))
        assertTrue(MmsSendConfParser.isAccepted(null))
    }

    @Test
    fun explicitOkStatusAccepted() {
        // Message-Type Send-Conf (0x8C 0x81), Response-Status Ok (0x92 0x80)
        val pdu = byteArrayOf(0x8C.toByte(), 0x81.toByte(), 0x92.toByte(), 0x80.toByte())
        val r = MmsSendConfParser.parse(pdu)
        assertTrue(r.ok)
        assertEquals(0x80, r.responseStatus)
        assertTrue(MmsSendConfParser.isAccepted(pdu))
    }

    @Test
    fun errorStatusRejected() {
        // Response-Status 0xC1 = permanent failure-ish service denied
        val pdu = byteArrayOf(0x8C.toByte(), 0x81.toByte(), 0x92.toByte(), 0xC1.toByte())
        val r = MmsSendConfParser.parse(pdu)
        assertFalse(r.ok)
        assertFalse(MmsSendConfParser.isAccepted(pdu))
        assertTrue(r.detail.contains("response_status"))
    }

    @Test
    fun nonEmptyWithoutStatusRejected() {
        // Avoid false-positive "sent" on random body
        val pdu = byteArrayOf(0x00, 0x01, 0x02, 0x03)
        assertFalse(MmsSendConfParser.isAccepted(pdu))
    }
}
