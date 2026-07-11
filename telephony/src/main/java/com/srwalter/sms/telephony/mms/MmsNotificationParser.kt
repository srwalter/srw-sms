package com.srwalter.sms.telephony.mms

import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ports.ParsedMmsNotification
import java.nio.charset.Charset
import java.util.UUID

/**
 * Best-effort NotificationInd field extraction from raw WAP MMS PDU bytes (PR12).
 *
 * Full AOSP PDU library lands with download/send. For notification persist we extract
 * content-location URL and optional headers via WSP/ASCII scanning.
 */
object MmsNotificationParser {

    private val URL_REGEX = Regex(
        """https?://[^\s\x00-\x1f"<>]+""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(pdu: ByteArray?): ParsedMmsNotification? {
        if (pdu == null || pdu.isEmpty()) return null

        val asLatin1 = pdu.toString(Charset.forName("ISO-8859-1"))
        val urlMatch = URL_REGEX.find(asLatin1) ?: return null
        val contentLocation = urlMatch.value.trimEnd('/', '>', '"', '\'', '\r', '\n', '\t', ' ')

        val transactionId = extractHeaderString(asLatin1, "X-Mms-Transaction-Id")
            ?: extractNearKeyword(pdu, byteArrayOf(0x98.toByte())) // Transaction-Id assigned number in some stacks
            ?: "tx-${UUID.nameUUIDFromBytes(pdu).toString().take(12)}"

        val from = extractHeaderString(asLatin1, "From")
            ?: extractPhoneLike(asLatin1)
        val subject = extractHeaderString(asLatin1, "Subject")
        val size = extractSize(asLatin1)
        val expiry = extractExpiry(asLatin1)

        return ParsedMmsNotification(
            transactionId = transactionId.take(128),
            contentLocation = contentLocation,
            fromAddress = from,
            subject = subject,
            expiryEpochMs = expiry,
            sizeBytes = size,
            rawPduSha256 = Idempotency.sha256Hex(pdu),
        )
    }

    private fun extractHeaderString(text: String, header: String): String? {
        val re = Regex("""$header\s*[:=]\s*([^\r\n]+)""", RegexOption.IGNORE_CASE)
        return re.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun extractPhoneLike(text: String): String? {
        val re = Regex("""\+?[0-9]{7,15}""")
        return re.find(text)?.value
    }

    private fun extractSize(text: String): Long? {
        val re = Regex("""X-Mms-Message-Size\s*[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
        return re.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    private fun extractExpiry(text: String): Long? {
        // Absolute epoch seconds sometimes present as decimal string
        val re = Regex("""X-Mms-Expiry\s*[:=]\s*(\d{9,13})""", RegexOption.IGNORE_CASE)
        val raw = re.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        return if (raw < 2_000_000_000L) raw * 1000L else raw
    }

    private fun extractNearKeyword(pdu: ByteArray, marker: ByteArray): String? {
        // Minimal binary scan — not a full WSP decoder
        if (marker.isEmpty()) return null
        outer@ for (i in 0 until pdu.size - marker.size) {
            for (j in marker.indices) {
                if (pdu[i + j] != marker[j]) continue@outer
            }
            val start = i + marker.size
            val end = (start + 32).coerceAtMost(pdu.size)
            val slice = pdu.copyOfRange(start, end)
            val s = slice.toString(Charsets.ISO_8859_1).takeWhile { it.code in 32..126 }
            if (s.length >= 4) return s.trim()
        }
        return null
    }
}
