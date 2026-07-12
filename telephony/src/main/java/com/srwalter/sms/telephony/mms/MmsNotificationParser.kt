package com.srwalter.sms.telephony.mms

import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ports.ParsedMmsNotification
import java.nio.charset.Charset
import java.util.UUID

/**
 * NotificationInd field extraction from WAP MMS PDU bytes.
 *
 * Handles:
 * - ASCII http(s) URL scan (legacy/simple)
 * - Binary WSP/MMS well-known fields (Content-Location 0x83, Transaction-Id 0x98, …)
 * - Optional WSP push header prefix before Message-Type
 */
object MmsNotificationParser {

    private val URL_REGEX = Regex(
        """https?://[^\s\x00-\x1f"<>\x80-\xff]+""",
        RegexOption.IGNORE_CASE,
    )

    // OMA-TS-MMS-ENC well-known field names (short-integer form: 0x80 | id)
    private const val FN_BCC = 0x81
    private const val FN_CC = 0x82
    private const val FN_CONTENT_LOCATION = 0x83
    private const val FN_CONTENT_TYPE = 0x84
    private const val FN_DATE = 0x85
    private const val FN_DELIVERY_REPORT = 0x86
    private const val FN_DELIVERY_TIME = 0x87
    private const val FN_EXPIRY = 0x88
    private const val FN_FROM = 0x89
    private const val FN_MESSAGE_CLASS = 0x8A
    private const val FN_MESSAGE_ID = 0x8B
    private const val FN_MESSAGE_TYPE = 0x8C
    private const val FN_MMS_VERSION = 0x8D
    private const val FN_MESSAGE_SIZE = 0x8E
    private const val FN_PRIORITY = 0x8F
    private const val FN_READ_REPORT = 0x90
    private const val FN_REPORT_ALLOWED = 0x91
    private const val FN_RESPONSE_STATUS = 0x92
    private const val FN_RESPONSE_TEXT = 0x93
    private const val FN_SENDER_VISIBILITY = 0x94
    private const val FN_STATUS = 0x95
    private const val FN_SUBJECT = 0x96
    private const val FN_TO = 0x97
    private const val FN_TRANSACTION_ID = 0x98

    private const val MESSAGE_TYPE_NOTIFICATION_IND = 0x82

    fun parse(pdu: ByteArray?): ParsedMmsNotification? {
        if (pdu == null || pdu.isEmpty()) return null

        val binary = parseBinaryHeaders(pdu)
        val asLatin1 = pdu.toString(Charset.forName("ISO-8859-1"))
        val asciiUrl = URL_REGEX.find(asLatin1)?.value
            ?.trimEnd('/', '>', '"', '\'', '\r', '\n', '\t', ' ', ')', ']')

        val contentLocation = binary.contentLocation
            ?: asciiUrl
            ?: return null

        val transactionId = binary.transactionId
            ?: extractHeaderString(asLatin1, "X-Mms-Transaction-Id")
            ?: extractNearKeyword(pdu, byteArrayOf(FN_TRANSACTION_ID.toByte()))
            ?: "tx-${UUID.nameUUIDFromBytes(pdu).toString().take(12)}"

        val from = binary.fromAddress
            ?: extractHeaderString(asLatin1, "From")
            ?: extractPhoneLike(asLatin1)

        val subject = binary.subject
            ?: extractHeaderString(asLatin1, "Subject")

        val size = binary.sizeBytes ?: extractSize(asLatin1)
        val expiry = binary.expiryEpochMs ?: extractExpiry(asLatin1)

        return ParsedMmsNotification(
            transactionId = transactionId.take(128),
            contentLocation = contentLocation.trim(),
            fromAddress = from,
            subject = subject,
            expiryEpochMs = expiry,
            sizeBytes = size,
            rawPduSha256 = Idempotency.sha256Hex(pdu),
        )
    }

    private data class BinaryFields(
        val contentLocation: String? = null,
        val transactionId: String? = null,
        val fromAddress: String? = null,
        val subject: String? = null,
        val sizeBytes: Long? = null,
        val expiryEpochMs: Long? = null,
    )

    /**
     * Walk MMS headers starting at Message-Type (0x8C). Skips a short WSP prefix if needed.
     */
    private fun parseBinaryHeaders(pdu: ByteArray): BinaryFields {
        val start = findMessageTypeOffset(pdu)
        if (start < 0) return BinaryFields()

        var i = start
        var contentLocation: String? = null
        var transactionId: String? = null
        var fromAddress: String? = null
        var subject: String? = null
        var sizeBytes: Long? = null
        var expiryEpochMs: Long? = null

        // Parse until we leave header territory or run out of bytes
        var guard = 0
        while (i < pdu.size && guard++ < 64) {
            val field = pdu[i].toInt() and 0xFF
            // End of headers often indicated by Content-Type then body; for NotificationInd
            // there is usually no multipart body — still stop on unknown low tags.
            if (field < 0x80 && field != 0) {
                // Possible text token / corruption — try skip
                i++
                continue
            }
            i++
            when (field) {
                FN_MESSAGE_TYPE -> {
                    if (i < pdu.size) i++ // value byte (0x82 = Notification-Ind)
                }
                FN_MMS_VERSION -> {
                    if (i < pdu.size) i++
                }
                FN_TRANSACTION_ID -> {
                    val (s, ni) = readTextString(pdu, i)
                    transactionId = s
                    i = ni
                }
                FN_CONTENT_LOCATION -> {
                    val (s, ni) = readTextString(pdu, i)
                    if (!s.isNullOrBlank()) contentLocation = s
                    i = ni
                }
                FN_FROM -> {
                    val (s, ni) = readEncodedStringAddress(pdu, i)
                    fromAddress = s
                    i = ni
                }
                FN_SUBJECT -> {
                    val (s, ni) = readEncodedString(pdu, i)
                    subject = s
                    i = ni
                }
                FN_MESSAGE_SIZE -> {
                    val (v, ni) = readLongInteger(pdu, i)
                    sizeBytes = v
                    i = ni
                }
                FN_EXPIRY -> {
                    val (v, ni) = readExpiry(pdu, i)
                    expiryEpochMs = v
                    i = ni
                }
                FN_DATE, FN_DELIVERY_TIME -> {
                    val (_, ni) = readLongInteger(pdu, i)
                    i = ni
                }
                FN_MESSAGE_CLASS, FN_PRIORITY, FN_DELIVERY_REPORT,
                FN_READ_REPORT, FN_REPORT_ALLOWED, FN_SENDER_VISIBILITY,
                FN_STATUS, FN_RESPONSE_STATUS,
                -> {
                    if (i < pdu.size) {
                        // short-integer or enum
                        val b = pdu[i].toInt() and 0xFF
                        if (b > 127) i++ else {
                            val (_, ni) = readTextString(pdu, i)
                            i = ni
                        }
                    }
                }
                FN_TO, FN_CC, FN_BCC, FN_MESSAGE_ID, FN_RESPONSE_TEXT -> {
                    val (_, ni) = readEncodedString(pdu, i)
                    i = ni
                }
                FN_CONTENT_TYPE -> {
                    // NotificationInd usually ends headers around here; parse and stop
                    i = skipContentType(pdu, i)
                    break
                }
                else -> {
                    // Unknown field: best-effort skip one value
                    if (i >= pdu.size) break
                    val b = pdu[i].toInt() and 0xFF
                    i = when {
                        b < 31 -> {
                            // short length then that many bytes
                            val len = b
                            i + 1 + len
                        }
                        b == 31 -> {
                            // uintvar length
                            val (len, after) = readUintvar(pdu, i + 1)
                            after + len.toInt().coerceAtMost(pdu.size - after)
                        }
                        b > 127 -> i + 1 // short-integer
                        else -> readTextString(pdu, i).second
                    }
                }
            }
            if (contentLocation != null && transactionId != null && fromAddress != null) {
                // have the essentials; can stop early
                // keep scanning briefly for size/expiry
            }
        }

        // Fallback: scan whole PDU for 0x83 Text-string that looks like URL
        if (contentLocation == null) {
            contentLocation = scanForContentLocation(pdu)
        }

        return BinaryFields(
            contentLocation = contentLocation,
            transactionId = transactionId,
            fromAddress = fromAddress,
            subject = subject,
            sizeBytes = sizeBytes,
            expiryEpochMs = expiryEpochMs,
        )
    }

    private fun findMessageTypeOffset(pdu: ByteArray): Int {
        for (i in 0 until minOf(pdu.size - 1, 64)) {
            if ((pdu[i].toInt() and 0xFF) == FN_MESSAGE_TYPE) {
                val v = pdu[i + 1].toInt() and 0xFF
                // Notification-Ind 0x82, Retrieve-Conf 0x84, etc.
                if (v in 0x80..0x97) return i
            }
        }
        // WSP may prepend; search deeper
        for (i in 0 until pdu.size - 1) {
            if ((pdu[i].toInt() and 0xFF) == FN_MESSAGE_TYPE &&
                (pdu[i + 1].toInt() and 0xFF) == MESSAGE_TYPE_NOTIFICATION_IND
            ) {
                return i
            }
        }
        return 0 // parse from start anyway
    }

    private fun scanForContentLocation(pdu: ByteArray): String? {
        var i = 0
        while (i < pdu.size - 8) {
            if ((pdu[i].toInt() and 0xFF) == FN_CONTENT_LOCATION) {
                val (s, _) = readTextString(pdu, i + 1)
                if (!s.isNullOrBlank() && (s.startsWith("http://", true) || s.startsWith("https://", true))) {
                    return s
                }
            }
            i++
        }
        return null
    }

    /** Text-string: optional quote char 0x22, then bytes until 0x00. */
    private fun readTextString(pdu: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= pdu.size) return null to start
        var i = start
        if ((pdu[i].toInt() and 0xFF) == 0x22) i++ // Quote
        val begin = i
        while (i < pdu.size && pdu[i] != 0.toByte()) i++
        if (i >= pdu.size) {
            // no null terminator — take printable run
            val end = (begin + 256).coerceAtMost(pdu.size)
            val s = pdu.copyOfRange(begin, end)
                .toString(Charsets.ISO_8859_1)
                .takeWhile { it.code in 32..126 }
            return s.takeIf { it.isNotBlank() } to end
        }
        val s = pdu.copyOfRange(begin, i).toString(Charsets.ISO_8859_1)
        return s to (i + 1)
    }

    private fun readEncodedString(pdu: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= pdu.size) return null to start
        val first = pdu[start].toInt() and 0xFF
        // Value-length then charset then text, or plain Text-string
        if (first < 32) {
            val (len, afterLen) = if (first == 31) {
                readUintvar(pdu, start + 1)
            } else {
                first.toLong() to (start + 1)
            }
            val end = (afterLen + len.toInt()).coerceAtMost(pdu.size)
            // skip charset short-integer if present
            var p = afterLen
            if (p < end && (pdu[p].toInt() and 0xFF) > 127) p++
            val s = pdu.copyOfRange(p, end)
                .toString(Charsets.UTF_8)
                .trim { it <= ' ' || it == '\u0000' }
            return s.takeIf { it.isNotBlank() } to end
        }
        return readTextString(pdu, start)
    }

    private fun readEncodedStringAddress(pdu: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= pdu.size) return null to start
        val first = pdu[start].toInt() and 0xFF
        // Address-present-token structure: value-length, address-present-token (128), Encoded-string-value
        if (first < 32) {
            val (len, afterLen) = if (first == 31) {
                readUintvar(pdu, start + 1)
            } else {
                first.toLong() to (start + 1)
            }
            val end = (afterLen + len.toInt()).coerceAtMost(pdu.size)
            var p = afterLen
            if (p < end && (pdu[p].toInt() and 0xFF) == 128) p++ // address-present-token
            val (s, _) = readEncodedString(pdu, p)
            val cleaned = s?.substringBefore('/')?.trim()
            return cleaned to end
        }
        val (s, ni) = readTextString(pdu, start)
        return s?.substringBefore('/')?.trim() to ni
    }

    private fun readLongInteger(pdu: ByteArray, start: Int): Pair<Long?, Int> {
        if (start >= pdu.size) return null to start
        val shortLen = pdu[start].toInt() and 0xFF
        if (shortLen == 0 || shortLen > 8 || start + 1 + shortLen > pdu.size) {
            // maybe short-integer
            if (shortLen > 127) {
                return (shortLen and 0x7F).toLong() to (start + 1)
            }
            return null to (start + 1)
        }
        var v = 0L
        for (k in 1..shortLen) {
            v = (v shl 8) or (pdu[start + k].toInt() and 0xFF).toLong()
        }
        return v to (start + 1 + shortLen)
    }

    private fun readExpiry(pdu: ByteArray, start: Int): Pair<Long?, Int> {
        if (start >= pdu.size) return null to start
        // Value-length + (Absolute-token|Relative-token) + Date-value|Delta-seconds
        val first = pdu[start].toInt() and 0xFF
        if (first < 32) {
            val len = if (first == 31) {
                val (l, a) = readUintvar(pdu, start + 1)
                // simplified
                return readLongInteger(pdu, a).let { (v, ni) ->
                    val ms = v?.let { if (it < 2_000_000_000L) it * 1000 else it }
                    ms to ni
                }
            } else {
                first
            }
            val after = start + 1
            if (after >= pdu.size) return null to after
            val token = pdu[after].toInt() and 0xFF
            val (v, ni) = readLongInteger(pdu, after + 1)
            val ms = when {
                v == null -> null
                token == 128 -> if (v < 2_000_000_000L) v * 1000 else v // absolute
                token == 129 -> System.currentTimeMillis() + v * 1000 // relative seconds
                else -> if (v < 2_000_000_000L) v * 1000 else v
            }
            return ms to maxOf(ni, after + 1 + len - 1)
        }
        val (v, ni) = readLongInteger(pdu, start)
        return v?.let { if (it < 2_000_000_000L) it * 1000 else it } to ni
    }

    private fun readUintvar(pdu: ByteArray, start: Int): Pair<Long, Int> {
        var i = start
        var result = 0L
        while (i < pdu.size) {
            val b = pdu[i].toInt() and 0xFF
            result = (result shl 7) or (b and 0x7F).toLong()
            i++
            if (b and 0x80 == 0) break
        }
        return result to i
    }

    private fun skipContentType(pdu: ByteArray, start: Int): Int {
        if (start >= pdu.size) return start
        val first = pdu[start].toInt() and 0xFF
        return when {
            first > 127 -> start + 1 // constrained media short
            first < 32 -> {
                val (len, after) = if (first == 31) readUintvar(pdu, start + 1) else first.toLong() to (start + 1)
                (after + len.toInt()).coerceAtMost(pdu.size)
            }
            else -> readTextString(pdu, start).second
        }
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
        val re = Regex("""X-Mms-Expiry\s*[:=]\s*(\d{9,13})""", RegexOption.IGNORE_CASE)
        val raw = re.find(text)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        return if (raw < 2_000_000_000L) raw * 1000L else raw
    }

    private fun extractNearKeyword(pdu: ByteArray, marker: ByteArray): String? {
        if (marker.isEmpty()) return null
        outer@ for (i in 0 until pdu.size - marker.size) {
            for (j in marker.indices) {
                if (pdu[i + j] != marker[j]) continue@outer
            }
            val start = i + marker.size
            val end = (start + 64).coerceAtMost(pdu.size)
            val slice = pdu.copyOfRange(start, end)
            val s = slice.toString(Charsets.ISO_8859_1).takeWhile { it.code in 32..126 }
            if (s.length >= 2) return s.trim()
        }
        return null
    }
}
