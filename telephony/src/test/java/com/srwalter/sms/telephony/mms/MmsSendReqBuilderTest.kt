package com.srwalter.sms.telephony.mms

import com.srwalter.sms.model.AttachmentDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MmsSendReqBuilderTest {

    @Test
    fun startsWithSendReqMessageType() {
        val pdu = MmsSendReqBuilder.build(
            recipients = listOf("+15025551212"),
            subject = null,
            body = "hello",
            parts = emptyList(),
            transactionId = "Ttest1",
        )
        // X-Mms-Message-Type (0x8C), m-send-req (0x80)
        assertEquals(0x8C, pdu[0].toInt() and 0xFF)
        assertEquals(0x80, pdu[1].toInt() and 0xFF)
        assertTrue(pdu.size > 20)
    }

    @Test
    fun includesNormalizedRecipientAsPlmn() {
        val pdu = MmsSendReqBuilder.build(
            recipients = listOf("5025551212"),
            subject = "Hi",
            body = "x",
            parts = emptyList(),
        )
        val latin1 = pdu.toString(Charsets.ISO_8859_1)
        assertTrue(latin1.contains("TYPE=PLMN"))
        // NANP normalize → +15025551212 → digits 15025551212
        assertTrue(latin1.contains("15025551212"))
    }

    @Test
    fun includesImagePartBytes() {
        val f = File.createTempFile("mms", ".jpg")
        try {
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
            f.writeBytes(jpeg)
            val pdu = MmsSendReqBuilder.build(
                recipients = listOf("+15025551212"),
                subject = null,
                body = "",
                parts = listOf(
                    AttachmentDraft(0, "image/jpeg", "a.jpg", f.absolutePath, jpeg.size.toLong()),
                ),
            )
            // JPEG magic should appear in PDU body
            val joined = pdu.toList()
            assertTrue(joined.windowed(2).any { it[0] == 0xFF.toByte() && it[1] == 0xD8.toByte() })
        } finally {
            f.delete()
        }
    }
}
