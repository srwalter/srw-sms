package com.srwalter.sms.telephony.mms

import com.srwalter.sms.domain.ports.MmsPduParser
import com.srwalter.sms.domain.ports.ParsedMmsPart
import com.srwalter.sms.domain.ports.ParsedRetrieveConf
import java.nio.charset.Charset

/**
 * Best-effort RetrieveConf parser (PR14).
 *
 * Uses WSP-ish binary header scanning plus media magic-byte recovery so common
 * carrier RetrieveConf PDUs yield text + image parts without a full AOSP PDU lib.
 */
class RetrieveConfParser : MmsPduParser {

    override fun parseRetrieveConf(bytes: ByteArray): ParsedRetrieveConf {
        if (bytes.isEmpty()) {
            return ParsedRetrieveConf(null, null, null, emptyList())
        }
        val latin1 = bytes.toString(Charset.forName("ISO-8859-1"))
        val from = extractFrom(latin1, bytes)
        val subject = extractSubject(latin1)
        val tx = extractTransactionId(latin1, bytes)

        val parts = LinkedHashMap<String, ParsedMmsPart>()
        extractByContentTypeTokens(bytes, latin1).forEach { p ->
            parts[partKey(p)] = p
        }
        extractImageMagics(bytes).forEach { p ->
            parts.putIfAbsent(partKey(p), p)
        }
        extractTextBlobs(bytes, latin1).forEach { p ->
            parts.putIfAbsent(partKey(p), p)
        }

        val list = parts.values
            .filterNot { it.contentType.equals("application/smil", ignoreCase = true) && it.data.size < 16 }
            .toList()
            .ifEmpty {
                listOf(
                    ParsedMmsPart(
                        contentType = "application/vnd.wap.mms-message",
                        name = "retrieveconf.bin",
                        data = bytes,
                    ),
                )
            }

        return ParsedRetrieveConf(
            fromAddress = from,
            subject = subject,
            transactionId = tx,
            parts = list,
        )
    }

    private fun partKey(p: ParsedMmsPart): String =
        "${p.contentType}|${p.data.size}|${p.data.firstOrNull() ?: 0}|${p.data.lastOrNull() ?: 0}"

    private fun extractFrom(latin1: String, bytes: ByteArray): String? {
        extractHeaderString(latin1, "From")?.let { raw ->
            return normalizeAddress(raw)
        }
        // Binary From (0x89) often followed by value-length + address-present-token + string
        val idx = indexOfByte(bytes, 0x89.toByte())
        if (idx >= 0 && idx + 2 < bytes.size) {
            val slice = bytes.copyOfRange(idx + 1, minOf(idx + 80, bytes.size))
            val s = slice.toString(Charsets.ISO_8859_1)
            val phone = PHONE_RE.find(s)?.value
            if (phone != null) return normalizeAddress(phone)
        }
        return PHONE_RE.find(latin1)?.value?.let { normalizeAddress(it) }
    }

    private fun extractSubject(latin1: String): String? {
        extractHeaderString(latin1, "Subject")?.let { return cleanText(it) }
        return null
    }

    private fun extractTransactionId(latin1: String, bytes: ByteArray): String? {
        extractHeaderString(latin1, "X-Mms-Transaction-Id")?.let { return it.take(128) }
        val idx = indexOfByte(bytes, 0x98.toByte())
        if (idx >= 0 && idx + 2 < bytes.size) {
            val s = bytes.copyOfRange(idx + 1, minOf(idx + 40, bytes.size))
                .toString(Charsets.ISO_8859_1)
                .takeWhile { it.code in 32..126 }
            if (s.length >= 2) return s.trim().take(128)
        }
        return null
    }

    private fun extractByContentTypeTokens(bytes: ByteArray, latin1: String): List<ParsedMmsPart> {
        val found = mutableListOf<ParsedMmsPart>()
        val tokens = listOf(
            "text/plain" to "text/plain",
            "text/html" to "text/html",
            "image/jpeg" to "image/jpeg",
            "image/jpg" to "image/jpeg",
            "image/png" to "image/png",
            "image/gif" to "image/gif",
            "image/webp" to "image/webp",
            "video/3gpp" to "video/3gpp",
            "video/mp4" to "video/mp4",
            "audio/amr" to "audio/amr",
            "audio/mpeg" to "audio/mpeg",
            "application/smil" to "application/smil",
        )
        for ((token, mime) in tokens) {
            var searchFrom = 0
            while (true) {
                val at = latin1.indexOf(token, searchFrom, ignoreCase = true)
                if (at < 0) break
                val dataStart = findDataStartAfterHeader(bytes, at + token.length)
                val data = slicePartData(bytes, dataStart, mime)
                if (data != null && data.isNotEmpty()) {
                    found += ParsedMmsPart(
                        contentType = mime,
                        name = defaultName(mime, found.size),
                        data = data,
                    )
                }
                searchFrom = at + token.length
            }
        }
        return found
    }

    private fun findDataStartAfterHeader(bytes: ByteArray, from: Int): Int {
        var i = from.coerceIn(0, bytes.size)
        // skip charset / name parameters and nulls / whitespace
        while (i < bytes.size && (bytes[i] == 0.toByte() || bytes[i].toInt() and 0xFF < 0x20 || bytes[i] == ';'.code.toByte())) {
            i++
            if (i - from > 64) break
        }
        // skip short ascii parameter tails
        var j = i
        while (j < bytes.size && j - i < 48) {
            val c = bytes[j].toInt() and 0xFF
            if (c == 0 || c >= 0x80) {
                // binary length or data
                if (c == 0) j++
                break
            }
            // still header-ish
            if (c == 0x0A || c == 0x0D) {
                j++
                break
            }
            j++
        }
        return j.coerceAtMost(bytes.size)
    }

    private fun slicePartData(bytes: ByteArray, start: Int, mime: String): ByteArray? {
        if (start >= bytes.size) return null
        return when {
            mime.startsWith("image/jpeg") -> extractJpeg(bytes, start)
            mime.startsWith("image/png") -> extractPng(bytes, start)
            mime.startsWith("image/gif") -> extractGif(bytes, start)
            mime.startsWith("text/") || mime == "application/smil" -> extractText(bytes, start)
            else -> {
                val end = minOf(start + MAX_PART_BYTES, bytes.size)
                if (end - start < 4) null else bytes.copyOfRange(start, end)
            }
        }
    }

    private fun extractImageMagics(bytes: ByteArray): List<ParsedMmsPart> {
        val out = mutableListOf<ParsedMmsPart>()
        var i = 0
        while (i < bytes.size - 4) {
            val jpeg = if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD8.toByte()) {
                extractJpeg(bytes, i)
            } else {
                null
            }
            if (jpeg != null) {
                out += ParsedMmsPart("image/jpeg", defaultName("image/jpeg", out.size), jpeg)
                i += jpeg.size
                continue
            }
            val png = if (
                bytes[i] == 0x89.toByte() &&
                bytes[i + 1] == 0x50.toByte() &&
                bytes[i + 2] == 0x4E.toByte() &&
                bytes[i + 3] == 0x47.toByte()
            ) {
                extractPng(bytes, i)
            } else {
                null
            }
            if (png != null) {
                out += ParsedMmsPart("image/png", defaultName("image/png", out.size), png)
                i += png.size
                continue
            }
            val gif = if (
                bytes[i] == 'G'.code.toByte() &&
                bytes[i + 1] == 'I'.code.toByte() &&
                bytes[i + 2] == 'F'.code.toByte()
            ) {
                extractGif(bytes, i)
            } else {
                null
            }
            if (gif != null) {
                out += ParsedMmsPart("image/gif", defaultName("image/gif", out.size), gif)
                i += gif.size
                continue
            }
            i++
        }
        return out
    }

    private fun extractTextBlobs(bytes: ByteArray, latin1: String): List<ParsedMmsPart> {
        // Prefer explicit text/plain already found; add a readable body if none.
        val readable = latin1.filter { it.code in 32..126 || it == '\n' || it == '\r' || it == '\t' }
        // skip if mostly binary
        if (readable.length < 8) return emptyList()
        // Avoid re-adding huge binary-as-text
        return emptyList()
    }

    private fun extractJpeg(bytes: ByteArray, start: Int): ByteArray? {
        if (start + 4 >= bytes.size) return null
        if (bytes[start] != 0xFF.toByte() || bytes[start + 1] != 0xD8.toByte()) {
            // search forward a little
            var s = start
            while (s < minOf(start + 32, bytes.size - 2)) {
                if (bytes[s] == 0xFF.toByte() && bytes[s + 1] == 0xD8.toByte()) {
                    return extractJpeg(bytes, s)
                }
                s++
            }
            return null
        }
        var i = start + 2
        while (i < bytes.size - 1) {
            if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) {
                val end = i + 2
                if (end - start > MAX_PART_BYTES) return null
                return bytes.copyOfRange(start, end)
            }
            i++
        }
        // truncated: take up to max
        val end = minOf(start + MAX_PART_BYTES, bytes.size)
        return if (end - start > 64) bytes.copyOfRange(start, end) else null
    }

    private fun extractPng(bytes: ByteArray, start: Int): ByteArray? {
        // Look for IEND chunk
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (start + sig.size > bytes.size) return null
        for (k in sig.indices) {
            if (bytes[start + k] != sig[k]) {
                // maybe offset
                var s = start
                while (s < minOf(start + 16, bytes.size - 8)) {
                    if (bytes[s] == sig[0]) return extractPng(bytes, s)
                    s++
                }
                return null
            }
        }
        val iend = findPattern(bytes, start + 8, byteArrayOf(0x49, 0x45, 0x4E, 0x44))
        if (iend < 0) {
            val end = minOf(start + MAX_PART_BYTES, bytes.size)
            return if (end - start > 32) bytes.copyOfRange(start, end) else null
        }
        val end = minOf(iend + 8, bytes.size) // IEND + CRC
        return bytes.copyOfRange(start, end)
    }

    private fun extractGif(bytes: ByteArray, start: Int): ByteArray? {
        if (start + 6 >= bytes.size) return null
        val end = minOf(start + MAX_PART_BYTES, bytes.size)
        // GIF ends with 0x3B trailer ideally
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

    private fun extractText(bytes: ByteArray, start: Int): ByteArray? {
        var i = start
        // skip NULs
        while (i < bytes.size && bytes[i] == 0.toByte()) i++
        val begin = i
        while (i < bytes.size && i - begin < MAX_TEXT_BYTES) {
            val c = bytes[i].toInt() and 0xFF
            if (c == 0) break
            // stop at next obvious binary header-ish high control run
            if (c < 0x09 && c != 0x0A && c != 0x0D) break
            i++
        }
        if (i <= begin) return null
        val slice = bytes.copyOfRange(begin, i)
        val text = slice.toString(Charsets.UTF_8).trim()
        if (text.length < 1) return null
        // discard pure content-type leftovers
        if (text.startsWith("charset=", ignoreCase = true) && text.length < 40) return null
        return text.toByteArray(Charsets.UTF_8)
    }

    private fun extractHeaderString(text: String, header: String): String? {
        val re = Regex("""$header\s*[:=]\s*([^\r\n\x00]+)""", RegexOption.IGNORE_CASE)
        return re.find(text)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun normalizeAddress(raw: String): String {
        var s = raw.trim()
        // strip /TYPE=PLMN style
        val slash = s.indexOf('/')
        if (slash > 0) s = s.substring(0, slash)
        s = s.removePrefix("\u0000").trim()
        return s.take(32)
    }

    private fun cleanText(raw: String): String =
        raw.replace("\u0000", "").trim().take(200)

    private fun defaultName(mime: String, index: Int): String {
        val ext = when {
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            mime.contains("png") -> "png"
            mime.contains("gif") -> "gif"
            mime.contains("webp") -> "webp"
            mime.contains("3gpp") -> "3gp"
            mime.contains("mp4") -> "mp4"
            mime.contains("amr") -> "amr"
            mime.contains("mpeg") -> "mp3"
            mime.contains("smil") -> "smil"
            mime.startsWith("text/") -> "txt"
            else -> "bin"
        }
        return "part${index}_$ext.$ext".replace(Regex("[^A-Za-z0-9._-]"), "_")
    }

    private fun indexOfByte(bytes: ByteArray, b: Byte): Int {
        for (i in bytes.indices) if (bytes[i] == b) return i
        return -1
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
        private const val MAX_TEXT_BYTES = 32 * 1024
    }
}
