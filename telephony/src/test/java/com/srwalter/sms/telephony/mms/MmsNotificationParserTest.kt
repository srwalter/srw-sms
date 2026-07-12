package com.srwalter.sms.telephony.mms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsNotificationParserTest {

    @Test
    fun parsesAsciiUrlInPdu() {
        val pdu = (
            "headers\u0000http://mmsc.example.com/retrieve?id=abc123\u0000more"
        ).toByteArray(Charsets.ISO_8859_1)
        val parsed = MmsNotificationParser.parse(pdu)
        assertNotNull(parsed)
        assertTrue(parsed!!.contentLocation.startsWith("http://mmsc.example.com/retrieve"))
    }

    @Test
    fun parsesBinaryContentLocationField() {
        // Minimal NotificationInd-like: Message-Type, Transaction-Id, Content-Location
        val url = "http://10.1.2.3/mms/msg001"
        val tx = "TXabc"
        val out = ArrayList<Byte>()
        out += 0x8C.toByte() // Message-Type
        out += 0x82.toByte() // Notification-Ind
        out += 0x98.toByte() // Transaction-Id
        out.addAll(tx.toByteArray(Charsets.ISO_8859_1).toList())
        out += 0x00
        out += 0x83.toByte() // Content-Location
        out.addAll(url.toByteArray(Charsets.ISO_8859_1).toList())
        out += 0x00
        out += 0x8D.toByte() // MMS-Version
        out += 0x92.toByte()

        val parsed = MmsNotificationParser.parse(out.toByteArray())
        assertNotNull(parsed)
        assertEquals(url, parsed!!.contentLocation)
        assertEquals(tx, parsed.transactionId)
    }

    @Test
    fun returnsNullWithoutLocation() {
        val pdu = byteArrayOf(0x8C.toByte(), 0x82.toByte(), 0x8D.toByte(), 0x92.toByte())
        assertEquals(null, MmsNotificationParser.parse(pdu))
    }
}
