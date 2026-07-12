package com.srwalter.sms.telephony.mms

import com.srwalter.sms.model.AttachmentDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RetrieveConfParserTest {

    private val parser = RetrieveConfParser()

    @Test
    fun roundTrip_sendReqMultipart_extractsTextAndJpeg() {
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0xFF.toByte(), 0xD9.toByte(),
        )
        val f = File.createTempFile("mms", ".jpg")
        try {
            f.writeBytes(jpeg)
            val pdu = MmsSendReqBuilder.build(
                recipients = listOf("+15025551212"),
                subject = "Hi",
                body = "hello world",
                parts = listOf(
                    AttachmentDraft(0, "image/jpeg", "photo.jpg", f.absolutePath, jpeg.size.toLong()),
                ),
                transactionId = "Tround1",
            )
            // Rewrite message-type to m-retrieve-conf (0x84) so header walker accepts it
            val retrieve = pdu.copyOf()
            // 0x8C 0x80 → 0x8C 0x84
            for (i in 0 until retrieve.size - 1) {
                if ((retrieve[i].toInt() and 0xFF) == 0x8C &&
                    (retrieve[i + 1].toInt() and 0xFF) == 0x80
                ) {
                    retrieve[i + 1] = 0x84.toByte()
                    break
                }
            }

            val parsed = parser.parseRetrieveConf(retrieve)
            assertTrue(
                "expected text part, got ${parsed.parts.map { it.contentType to it.data.size }}",
                parsed.parts.any {
                    it.contentType.startsWith("text/plain") &&
                        it.data.toString(Charsets.UTF_8).contains("hello")
                },
            )
            assertTrue(
                "expected jpeg part, got ${parsed.parts.map { it.contentType to it.data.size }}",
                parsed.parts.any {
                    it.contentType.startsWith("image/jpeg") && it.data.size >= jpeg.size
                },
            )
        } finally {
            f.delete()
        }
    }

    @Test
    fun rejectsJunkSmilTokenAsPart() {
        // Simulate old bug: only the ASCII content-type token present as "part"
        val junk = byteArrayOf(
            0x8C.toByte(), 0x84.toByte(), // message-type retrieve-conf
            0x98.toByte(), // transaction-id
            'T'.code.toByte(), '1'.code.toByte(), 0,
            0x8D.toByte(), 0x92.toByte(), // version
            0x84.toByte(), 0xA3.toByte(), // content-type multipart.mixed
            0x01, // 1 entry
            0x10, // headersLen
            0x15, // dataLen = 21
        ) + "H\u001bapplication/smil".toByteArray(Charsets.ISO_8859_1).let {
            // pad headers + data to match lengths loosely — parser should still not accept as SMIL
            ByteArray(0x10) { 0 } + it.copyOf(0x15)
        }

        val parsed = parser.parseRetrieveConf(junk)
        assertTrue(
            "must not treat content-type crumbs as SMIL: ${parsed.parts}",
            parsed.parts.none {
                it.contentType.contains("smil", ignoreCase = true) && it.data.size < 40
            },
        )
    }

    @Test
    fun magicJpegFallbackWhenNoMultipart() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        // Minimal headers ending with Content-Type application/octet-stream, then raw jpeg body
        // (not multipart — forces magic-byte recovery)
        val pdu = byteArrayOf(
            0x8C.toByte(), 0x84.toByte(), // message-type m-retrieve-conf
            0x98.toByte(), 'T'.code.toByte(), 'x'.code.toByte(), 0, // transaction-id
            0x8D.toByte(), 0x92.toByte(), // mms-version 1.2
            0x84.toByte(), // content-type field
        ) + "application/octet-stream".toByteArray(Charsets.US_ASCII) + byteArrayOf(0) + jpeg
        val parsed = parser.parseRetrieveConf(pdu)
        assertTrue(
            "parts=${parsed.parts.map { it.contentType to it.data.size }}",
            parsed.parts.any { it.contentType == "image/jpeg" },
        )
        assertEquals(jpeg.size, parsed.parts.first { it.contentType == "image/jpeg" }.data.size)
    }
}
