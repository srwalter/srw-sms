package com.srwalter.sms.telephony.mms

import com.srwalter.sms.domain.ports.MmsPduParser
import com.srwalter.sms.domain.ports.ParsedMmsPart
import com.srwalter.sms.domain.ports.ParsedRetrieveConf
import java.nio.charset.Charset

/**
 * RetrieveConf (m-retrieve-conf) parser.
 *
 * Primary path: binary MMS headers until Content-Type, then WSP multipart
 * (`application/vnd.wap.multipart.related|mixed`) entries:
 * `nEntries × (headersLen, dataLen, headers, data)`.
 *
 * Fallback: JPEG/PNG/GIF magic scan + real SMIL/text recovery.
 * Avoids the old bug of treating the ASCII "application/smil" token as part data.
 */
class RetrieveConfParser : MmsPduParser {

    override fun parseRetrieveConf(bytes: ByteArray): ParsedRetrieveConf {
        if (bytes.isEmpty()) {
            return ParsedRetrieveConf(null, null, null, emptyList())
        }

        val header = parseMmsHeaders(bytes)
        val multipartParts = if (header.bodyStart in 1 until bytes.size) {
            parseMultipartBody(bytes, header.bodyStart)
        } else {
            emptyList()
        }

        val parts = LinkedHashMap<String, ParsedMmsPart>()
        multipartParts.forEach { p -> parts[partKey(p)] = p }

        // Magic-byte recovery when multipart missed media (common OEM quirks)
        if (parts.none { it.value.contentType.startsWith("image/") }) {
            extractImageMagics(bytes).forEach { p -> parts.putIfAbsent(partKey(p), p) }
        }
        if (parts.none { isRealSmil(it.value) }) {
            extractSmilDocuments(bytes).forEach { p -> parts.putIfAbsent(partKey(p), p) }
        }
        if (parts.none { it.value.contentType.startsWith("text/plain") }) {
            // only if we have no text yet
        }

        // Drop junk "smil" stubs that are just content-type header fragments
        val cleaned = parts.values
            .filterNot { isJunkPart(it) }
            .toList()
            .ifEmpty {
                // Last resort: keep whole PDU so bytes are not lost
                listOf(
                    ParsedMmsPart(
                        contentType = "application/vnd.wap.mms-message",
                        name = "retrieveconf.bin",
                        data = bytes,
                    ),
                )
            }

        return ParsedRetrieveConf(
            fromAddress = header.from,
            subject = header.subject,
            transactionId = header.transactionId,
            parts = cleaned,
            toAddresses = header.toAddresses,
        )
    }

    // ── Header walk ─────────────────────────────────────────────────────────

    private data class HeaderResult(
        val from: String?,
        val subject: String?,
        val transactionId: String?,
        val bodyStart: Int,
        val toAddresses: List<String> = emptyList(),
    )

    private fun parseMmsHeaders(bytes: ByteArray): HeaderResult {
        val start = findMessageTypeOffset(bytes).let { if (it >= 0) it else 0 }
        var i = start
        var from: String? = null
        var subject: String? = null
        var transactionId: String? = null
        val toAddresses = ArrayList<String>()
        var bodyStart = -1
        var guard = 0

        while (i < bytes.size && guard++ < 80) {
            val field = bytes[i].toInt() and 0xFF
            if (field < 0x80 && field != 0) {
                i++
                continue
            }
            i++
            when (field) {
                FN_MESSAGE_TYPE -> if (i < bytes.size) i++
                FN_MMS_VERSION -> if (i < bytes.size) i++
                FN_TRANSACTION_ID -> {
                    val (s, ni) = readTextString(bytes, i)
                    transactionId = s
                    i = ni
                }
                FN_FROM -> {
                    val (s, ni) = readEncodedStringAddress(bytes, i)
                    from = s
                    i = ni
                }
                FN_SUBJECT -> {
                    val (s, ni) = readEncodedString(bytes, i)
                    subject = s
                    i = ni
                }
                FN_DATE, FN_DELIVERY_TIME, FN_MESSAGE_SIZE -> {
                    val (_, ni) = readLongInteger(bytes, i)
                    i = ni
                }
                FN_TO, FN_CC, FN_BCC -> {
                    // Value-length form may use charset or address tokens (0x80/0xEA…);
                    // readEncodedString skips a leading high byte then takes the text.
                    val (s, ni) = readEncodedString(bytes, i)
                    normalizeAddress(s)?.let { toAddresses += it }
                    i = ni
                }
                FN_MESSAGE_ID, FN_RESPONSE_TEXT -> {
                    val (_, ni) = readEncodedString(bytes, i)
                    i = ni
                }
                FN_MESSAGE_CLASS, FN_PRIORITY, FN_DELIVERY_REPORT,
                FN_READ_REPORT, FN_REPORT_ALLOWED, FN_SENDER_VISIBILITY,
                FN_STATUS, FN_RESPONSE_STATUS, FN_RETRIEVE_STATUS,
                -> {
                    if (i < bytes.size) {
                        val b = bytes[i].toInt() and 0xFF
                        i = if (b > 127) i + 1 else readTextString(bytes, i).second
                    }
                }
                FN_CONTENT_TYPE -> {
                    // Content-Type value of the *message body*; body begins immediately after.
                    i = skipContentTypeValue(bytes, i)
                    bodyStart = i
                    // done with headers
                    return HeaderResult(from, subject, transactionId, bodyStart, toAddresses)
                }
                else -> {
                    if (i >= bytes.size) break
                    val b = bytes[i].toInt() and 0xFF
                    i = when {
                        b < 31 -> i + 1 + b
                        b == 31 -> {
                            val (len, after) = readUintvar(bytes, i + 1)
                            after + len.toInt().coerceAtMost(bytes.size - after)
                        }
                        b > 127 -> i + 1
                        else -> readTextString(bytes, i).second
                    }
                }
            }
        }

        // Fallback: scan for multipart entry count near middle of PDU
        if (bodyStart < 0) {
            bodyStart = guessBodyStart(bytes)
        }
        if (from == null) {
            from = PHONE_RE.find(bytes.toString(Charset.forName("ISO-8859-1")))?.value
        }
        return HeaderResult(from, subject, transactionId, bodyStart, toAddresses)
    }

    private fun findMessageTypeOffset(bytes: ByteArray): Int {
        for (i in 0 until minOf(bytes.size - 1, 64)) {
            if ((bytes[i].toInt() and 0xFF) == FN_MESSAGE_TYPE) {
                val v = bytes[i + 1].toInt() and 0xFF
                // m-retrieve-conf=0x84, m-send-req=0x80, m-send-conf=0x81, …
                if (v in 0x80..0x87) return i
            }
        }
        return -1
    }

    private fun guessBodyStart(bytes: ByteArray): Int {
        // Look for Content-Type field (0x84) as a *header field*, not the message-type
        // value byte 0x84 (m-retrieve-conf). Require a preceding high field tag pattern
        // and that the value decodes as a known media type / multipart.
        val mt = findMessageTypeOffset(bytes)
        val from = if (mt >= 0) mt + 2 else 0
        for (i in from until minOf(bytes.size - 2, 512)) {
            if ((bytes[i].toInt() and 0xFF) != FN_CONTENT_TYPE) continue
            // Avoid matching random 0x84 inside data: next byte should look like CT value
            val next = bytes[i + 1].toInt() and 0xFF
            val looksLikeCt = next > 127 || next < 32 || next in 32..126
            if (!looksLikeCt) continue
            // Prefer multipart well-knowns (0x22/0x23 → short-int 0xA2/0xA3)
            if (next == 0xA2 || next == 0xA3 || next == 0xA4 || next < 32 || next in 32..126) {
                return skipContentTypeValue(bytes, i + 1)
            }
        }
        return -1
    }

    // ── Multipart body ──────────────────────────────────────────────────────

    private fun parseMultipartBody(bytes: ByteArray, bodyStart: Int): List<ParsedMmsPart> {
        if (bodyStart < 0 || bodyStart >= bytes.size) return emptyList()
        // First byte(s) = nEntries (uintvar). Sanity: 1..64 parts.
        val (nEntriesLong, afterCount) = readUintvar(bytes, bodyStart)
        val nEntries = nEntriesLong.toInt()
        if (nEntries !in 1..64) {
            // Maybe bodyStart is wrong — try nearby offsets
            for (delta in 0..8) {
                val at = bodyStart + delta
                if (at >= bytes.size) break
                val (n2, a2) = readUintvar(bytes, at)
                if (n2.toInt() in 1..32) {
                    return parseMultipartEntries(bytes, a2, n2.toInt())
                }
            }
            return emptyList()
        }
        return parseMultipartEntries(bytes, afterCount, nEntries)
    }

    private fun parseMultipartEntries(bytes: ByteArray, start: Int, nEntries: Int): List<ParsedMmsPart> {
        val out = ArrayList<ParsedMmsPart>(nEntries)
        var i = start
        repeat(nEntries) { index ->
            if (i >= bytes.size) return out
            val (headersLenL, afterH) = readUintvar(bytes, i)
            val headersLen = headersLenL.toInt()
            if (headersLen < 0 || headersLen > bytes.size - afterH) return out
            val (dataLenL, afterD) = readUintvar(bytes, afterH)
            val dataLen = dataLenL.toInt()
            if (dataLen < 0 || afterD + headersLen + dataLen > bytes.size) return out
            val headersStart = afterD
            val dataStart = headersStart + headersLen
            val headers = bytes.copyOfRange(headersStart, dataStart)
            val data = bytes.copyOfRange(dataStart, dataStart + dataLen)
            i = dataStart + dataLen

            val meta = parsePartHeaders(headers)
            val mime = meta.contentType
                ?: sniffMime(data)
                ?: "application/octet-stream"
            val name = meta.contentLocation
                ?: meta.contentId
                ?: defaultName(mime, index)
            if (data.isEmpty() && !mime.startsWith("text/")) {
                // skip empty non-text parts
            } else {
                out += ParsedMmsPart(
                    contentType = mime,
                    name = sanitizeName(name, mime, index),
                    data = data,
                )
            }
        }
        return out
    }

    private data class PartMeta(
        val contentType: String?,
        val contentId: String?,
        val contentLocation: String?,
    )

    /**
     * Part headers: first value is Content-Type (no field name), then optional
     * well-known headers (Content-ID 0xC0, Content-Location 0x8E, …).
     */
    private fun parsePartHeaders(headers: ByteArray): PartMeta {
        if (headers.isEmpty()) return PartMeta(null, null, null)
        var i = 0
        val (ct, afterCt) = readContentTypeValue(headers, 0)
        i = afterCt
        var contentId: String? = null
        var contentLocation: String? = null
        var guard = 0
        while (i < headers.size && guard++ < 16) {
            val field = headers[i].toInt() and 0xFF
            i++
            when (field) {
                0xC0, 0x40 -> { // Content-ID (well-known)
                    val (s, ni) = readQuotedOrText(headers, i)
                    contentId = s?.trim('<', '>', '"', ' ')
                    i = ni
                }
                0x8E, 0x0E -> { // Content-Location
                    val (s, ni) = readTextString(headers, i)
                    contentLocation = s
                    i = ni
                }
                0x8F, 0x2E -> { // Content-Disposition-ish / skip length value
                    i = skipContentTypeValue(headers, i) // similar length encoding
                }
                else -> {
                    if (i > headers.size) break
                    val b = if (i - 1 < headers.size) field else 0
                    // best-effort: if looks like short-integer value already consumed field only
                    if (b in 1..30 && i + b <= headers.size) {
                        i += b
                    } else if (b == 31 && i < headers.size) {
                        val (len, after) = readUintvar(headers, i)
                        i = after + len.toInt().coerceAtMost(headers.size - after)
                    } else if (b in 32..127) {
                        // started a text string without consuming first char properly
                        i = readTextString(headers, i - 1).second
                    }
                    // else short-int value already advanced past field
                }
            }
        }
        return PartMeta(ct, contentId, contentLocation)
    }

    private fun readContentTypeValue(bytes: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= bytes.size) return null to start
        val first = bytes[start].toInt() and 0xFF
        // Constrained-media short-integer: 0x80 | wellKnown
        if (first > 127) {
            return wellKnownMime(first and 0x7F) to (start + 1)
        }
        // Content-general-form: Value-length + media + params
        if (first < 32) {
            val (len, after) = if (first == 31) {
                readUintvar(bytes, start + 1)
            } else {
                first.toLong() to (start + 1)
            }
            val end = (after + len.toInt()).coerceAtMost(bytes.size)
            if (after >= end) return null to end
            val media = bytes[after].toInt() and 0xFF
            val mime = if (media > 127) {
                wellKnownMime(media and 0x7F)
            } else {
                readTextString(bytes, after).first
            }
            return mime to end
        }
        // Extension-media = Text-string
        return readTextString(bytes, start)
    }

    private fun skipContentTypeValue(bytes: ByteArray, start: Int): Int =
        readContentTypeValue(bytes, start).second

    /**
     * WSP well-known content types (WAP-230 Table 40 / AOSP PduContentTypes).
     * Short-integer form is (code | 0x80), e.g. 0xB3 → code 0x33 = multipart.related.
     */
    private fun wellKnownMime(code: Int): String? = when (code) {
        0x00 -> "*/*"
        0x02 -> "text/html"
        0x03 -> "text/plain"
        0x07 -> "text/x-vCard"
        0x1C -> "image/*"
        0x1D -> "image/gif"
        0x1E -> "image/jpeg"
        0x1F -> "image/tiff"
        0x20 -> "image/png"
        0x21 -> "image/vnd.wap.wbmp"
        0x22 -> "application/vnd.wap.multipart.*"
        0x23 -> "application/vnd.wap.multipart.mixed"
        0x24 -> "application/vnd.wap.multipart.form-data"
        0x26 -> "application/vnd.wap.multipart.alternative"
        0x33 -> "application/vnd.wap.multipart.related"
        0x3E -> "application/vnd.wap.mms-message"
        else -> null
    }

    // ── Fallbacks ───────────────────────────────────────────────────────────

    private fun extractImageMagics(bytes: ByteArray): List<ParsedMmsPart> {
        val out = mutableListOf<ParsedMmsPart>()
        var i = 0
        while (i <= bytes.size - 4) {
            if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD8.toByte()) {
                val jpeg = extractJpeg(bytes, i)
                if (jpeg != null) {
                    out += ParsedMmsPart("image/jpeg", defaultName("image/jpeg", out.size), jpeg)
                    i += jpeg.size
                    continue
                }
            }
            if (bytes[i] == 0x89.toByte() &&
                bytes[i + 1] == 0x50.toByte() &&
                bytes[i + 2] == 0x4E.toByte() &&
                bytes[i + 3] == 0x47.toByte()
            ) {
                val png = extractPng(bytes, i)
                if (png != null) {
                    out += ParsedMmsPart("image/png", defaultName("image/png", out.size), png)
                    i += png.size
                    continue
                }
            }
            if (bytes[i] == 'G'.code.toByte() &&
                bytes[i + 1] == 'I'.code.toByte() &&
                bytes[i + 2] == 'F'.code.toByte()
            ) {
                val gif = extractGif(bytes, i)
                if (gif != null) {
                    out += ParsedMmsPart("image/gif", defaultName("image/gif", out.size), gif)
                    i += gif.size
                    continue
                }
            }
            i++
        }
        return out
    }

    private fun extractSmilDocuments(bytes: ByteArray): List<ParsedMmsPart> {
        val latin1 = bytes.toString(Charset.forName("ISO-8859-1"))
        val out = mutableListOf<ParsedMmsPart>()
        // Prefer well-formed <smil>...</smil>
        val re = Regex("""(?is)<smil\b[^>]*>.*?</smil>""")
        for (m in re.findAll(latin1)) {
            val xml = m.value
            if (xml.length < 20) continue
            out += ParsedMmsPart(
                contentType = "application/smil",
                name = defaultName("application/smil", out.size),
                data = xml.toByteArray(Charsets.UTF_8),
            )
        }
        return out
    }

    private fun extractJpeg(bytes: ByteArray, start: Int): ByteArray? {
        // Need at least SOI (2) + EOI (2) = 4 bytes
        if (start + 4 > bytes.size) return null
        if (bytes[start] != 0xFF.toByte() || bytes[start + 1] != 0xD8.toByte()) return null
        var i = start + 2
        while (i < bytes.size - 1) {
            if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) {
                val end = i + 2
                if (end - start > MAX_PART_BYTES) return null
                return bytes.copyOfRange(start, end)
            }
            i++
        }
        val end = minOf(start + MAX_PART_BYTES, bytes.size)
        return if (end - start > 64) bytes.copyOfRange(start, end) else null
    }

    private fun extractPng(bytes: ByteArray, start: Int): ByteArray? {
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (start + sig.size > bytes.size) return null
        for (k in sig.indices) {
            if (bytes[start + k] != sig[k]) return null
        }
        val iend = findPattern(bytes, start + 8, byteArrayOf(0x49, 0x45, 0x4E, 0x44))
        if (iend < 0) {
            val end = minOf(start + MAX_PART_BYTES, bytes.size)
            return if (end - start > 32) bytes.copyOfRange(start, end) else null
        }
        return bytes.copyOfRange(start, minOf(iend + 8, bytes.size))
    }

    private fun extractGif(bytes: ByteArray, start: Int): ByteArray? {
        if (start + 6 >= bytes.size) return null
        val end = minOf(start + MAX_PART_BYTES, bytes.size)
        var trailer = -1
        for (i in end - 1 downTo start + 10) {
            if (bytes[i] == 0x3B.toByte()) {
                trailer = i
                break
            }
        }
        val cut = if (trailer > start) trailer + 1 else end
        return if (cut - start > 16) bytes.copyOfRange(start, cut) else null
    }

    // ── Primitives ──────────────────────────────────────────────────────────

    private fun readTextString(bytes: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= bytes.size) return null to start
        var i = start
        if ((bytes[i].toInt() and 0xFF) == 0x22) i++ // Quote
        val begin = i
        while (i < bytes.size && bytes[i] != 0.toByte()) i++
        if (i >= bytes.size) {
            val end = (begin + 256).coerceAtMost(bytes.size)
            val s = bytes.copyOfRange(begin, end).toString(Charsets.ISO_8859_1)
                .takeWhile { it.code in 32..126 }
            return s.takeIf { it.isNotEmpty() } to end
        }
        val s = bytes.copyOfRange(begin, i).toString(Charsets.ISO_8859_1)
        return s to (i + 1)
    }

    private fun readQuotedOrText(bytes: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= bytes.size) return null to start
        return if ((bytes[start].toInt() and 0xFF) == 0x22) {
            readTextString(bytes, start)
        } else {
            readTextString(bytes, start)
        }
    }

    private fun readEncodedString(bytes: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= bytes.size) return null to start
        val first = bytes[start].toInt() and 0xFF
        if (first < 32) {
            val (len, afterLen) = if (first == 31) {
                readUintvar(bytes, start + 1)
            } else {
                first.toLong() to (start + 1)
            }
            val end = (afterLen + len.toInt()).coerceAtMost(bytes.size)
            var p = afterLen
            if (p < end && (bytes[p].toInt() and 0xFF) > 127) p++ // charset
            val s = bytes.copyOfRange(p, end).toString(Charsets.UTF_8).trim { it <= ' ' || it == '\u0000' }
            return s.takeIf { it.isNotEmpty() } to end
        }
        return readTextString(bytes, start)
    }

    private fun readEncodedStringAddress(bytes: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= bytes.size) return null to start
        val first = bytes[start].toInt() and 0xFF
        if (first < 32) {
            val (len, afterLen) = if (first == 31) {
                readUintvar(bytes, start + 1)
            } else {
                first.toLong() to (start + 1)
            }
            val end = (afterLen + len.toInt()).coerceAtMost(bytes.size)
            var p = afterLen
            if (p < end && (bytes[p].toInt() and 0xFF) == 128) p++ // address-present-token
            val (s, _) = readEncodedString(bytes, p)
            return normalizeAddress(s) to end
        }
        val (s, ni) = readTextString(bytes, start)
        return normalizeAddress(s) to ni
    }

    private fun readLongInteger(bytes: ByteArray, start: Int): Pair<Long?, Int> {
        if (start >= bytes.size) return null to start
        val shortLen = bytes[start].toInt() and 0xFF
        if (shortLen == 0 || shortLen > 8 || start + 1 + shortLen > bytes.size) {
            return null to (start + 1)
        }
        var v = 0L
        for (k in 1..shortLen) {
            v = (v shl 8) or (bytes[start + k].toInt() and 0xFF).toLong()
        }
        return v to (start + 1 + shortLen)
    }

    private fun readUintvar(bytes: ByteArray, start: Int): Pair<Long, Int> {
        var result = 0L
        var i = start
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            i++
            result = (result shl 7) or (b and 0x7F).toLong()
            if (b and 0x80 == 0) break
            if (i - start > 5) break
        }
        return result to i
    }

    private fun normalizeAddress(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var s = raw.trim()
        val slash = s.indexOf('/')
        if (slash > 0) s = s.substring(0, slash)
        s = s.removePrefix("\u0000").trim()
        return s.takeIf { it.isNotBlank() }?.take(32)
    }

    private fun sniffMime(data: ByteArray): String? {
        if (data.size >= 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()) return "image/jpeg"
        if (data.size >= 4 && data[0] == 0x89.toByte() && data[1] == 0x50.toByte()) return "image/png"
        if (data.size >= 3 && data[0] == 'G'.code.toByte() && data[1] == 'I'.code.toByte()) return "image/gif"
        val head = data.take(64).toByteArray().toString(Charsets.ISO_8859_1)
        if (head.contains("<smil", ignoreCase = true)) return "application/smil"
        if (data.all { b ->
                val c = b.toInt() and 0xFF
                c == 0x09 || c == 0x0A || c == 0x0D || c in 32..126
            } && data.isNotEmpty()
        ) {
            return "text/plain"
        }
        return null
    }

    private fun isRealSmil(p: ParsedMmsPart): Boolean {
        if (!p.contentType.contains("smil", ignoreCase = true)) return false
        val s = p.data.toString(Charsets.UTF_8)
        return s.contains("<smil", ignoreCase = true) || s.contains("<par", ignoreCase = true)
    }

    private fun isJunkPart(p: ParsedMmsPart): Boolean {
        if (p.data.isEmpty()) return true
        // Fake SMIL that is just "application/smil" content-type crumbs
        if (p.contentType.contains("smil", ignoreCase = true)) {
            val s = p.data.toString(Charsets.UTF_8)
            if (!s.contains('<')) return true
            if (s.length < 20) return true
            if (s.contains("application/smil") && !s.contains("<smil", ignoreCase = true)) return true
        }
        // Content-type token mis-captured as text
        if (p.contentType.startsWith("text/") && p.data.size < 40) {
            val s = p.data.toString(Charsets.UTF_8).trim()
            if (s.startsWith("charset=", ignoreCase = true)) return true
            if (s.equals("application/smil", ignoreCase = true)) return true
            if (s.startsWith("application/", ignoreCase = true) && !s.contains(' ')) return true
        }
        return false
    }

    private fun partKey(p: ParsedMmsPart): String =
        "${p.contentType}|${p.data.size}|${p.data.firstOrNull() ?: 0}|${p.data.lastOrNull() ?: 0}"

    private fun defaultName(mime: String, index: Int): String {
        val ext = when {
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            mime.contains("png") -> "png"
            mime.contains("gif") -> "gif"
            mime.contains("webp") -> "webp"
            mime.contains("smil") -> "smil"
            mime.startsWith("text/") -> "txt"
            else -> "bin"
        }
        return "part$index.$ext"
    }

    private fun sanitizeName(name: String, mime: String, index: Int): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._@-]"), "_").take(80)
        return cleaned.ifBlank { defaultName(mime, index) }
    }

    private fun findPattern(bytes: ByteArray, from: Int, pattern: ByteArray): Int {
        outer@ for (i in from..bytes.size - pattern.size) {
            for (j in pattern.indices) {
                if (bytes[i + j] != pattern[j]) continue@outer
            }
            return i
        }
        return -1
    }

    companion object {
        private val PHONE_RE = Regex("""\+?[0-9]{7,15}""")
        private const val MAX_PART_BYTES = 2 * 1024 * 1024

        private const val FN_BCC = 0x81
        private const val FN_CC = 0x82
        private const val FN_CONTENT_LOCATION = 0x83
        private const val FN_CONTENT_TYPE = 0x84
        private const val FN_DATE = 0x85
        private const val FN_DELIVERY_REPORT = 0x86
        private const val FN_DELIVERY_TIME = 0x87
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
        private const val FN_RETRIEVE_STATUS = 0x99
    }
}
