package com.srwalter.sms.telephony.mms

import com.srwalter.sms.model.AttachmentDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class RetrieveConfParserTest {

    private val parser = RetrieveConfParser()

    /**
     * Real AT&T RetrieveConf captured from device (group text MMS, body "Yes lol").
     * Previously mis-parsed as a 21-byte application/smil stub → UI showed "(attachment)".
     */
    @Test
    fun realCarrierGroupTextMms_extractsSmilAndBody() {
        val b64 =
            "jISYRTJOMTAwNjkwNzEyMDA1MzAyMTAwMDY5MDAwMTEwMDAxAI2RlxjqKzE1MDIzMTkwMjE4L1RZUEU9UExNTgCXGOorMTUwMjI2NTY1MDIvVFlQRT1QTE1OAIqAj4GQgYkYgCsxMjcwMjE3MzI2Mi9UWVBFPVBMTU4AizA3MTIwMDUzMDIxMDAwNjkwMDAxMQCFBGpS5W6GgZmAmk9rAIQbs4o8c21pbD4AiWFwcGxpY2F0aW9uL3NtaWwAAi+BSBthcHBsaWNhdGlvbi9zbWlsAIVzbWlsLnhtbADAIjxzbWlsPgCOc21pbC54bWwAPHNtaWw+PGhlYWQ+PGxheW91dD48cm9vdC1sYXlvdXQvPjxyZWdpb24gaWQ9IlRleHQiIHRvcD0iMCIgbGVmdD0iMCIgaGVpZ2h0PSIxMDAlIiB3aWR0aD0iMTAwJSIvPjwvbGF5b3V0PjwvaGVhZD48Ym9keT48cGFyIGR1cj0iNTAwMG1zIj48dGV4dCBzcmM9InRleHQwMDAwMDEudHh0IiByZWdpb249IlRleHQiIC8+PC9wYXI+PC9ib2R5Pjwvc21pbD4zBxODhXRleHQwMDAwMDEudHh0AIHqwCI8dGV4dDAwMDAwMT4AjnRleHQwMDAwMDEudHh0AFllcyBsb2w="
        val pdu = Base64.getDecoder().decode(b64)
        val parsed = parser.parseRetrieveConf(pdu)
        val summary = parsed.parts.map { "${it.contentType}:${it.data.size}:${it.data.toString(Charsets.UTF_8).take(40)}" }
        assertTrue("from should be present: ${parsed.fromAddress}", !parsed.fromAddress.isNullOrBlank())
        assertTrue(
            "expected real SMIL XML, got $summary",
            parsed.parts.any {
                it.contentType.contains("smil", ignoreCase = true) &&
                    it.data.toString(Charsets.UTF_8).contains("<smil", ignoreCase = true)
            },
        )
        assertTrue(
            "expected text body 'Yes lol', got $summary",
            parsed.parts.any {
                it.contentType.startsWith("text/") &&
                    it.data.toString(Charsets.UTF_8).contains("Yes lol")
            },
        )
        assertTrue(
            "must not keep 21-byte junk smil only: $summary",
            parsed.parts.none {
                it.contentType.contains("smil") && it.data.size < 40
            },
        )
        // Group roster: two To recipients on the captured PDU
        assertTrue(
            "expected To addresses for group thread, got ${parsed.toAddresses}",
            parsed.toAddresses.size >= 2,
        )
    }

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
