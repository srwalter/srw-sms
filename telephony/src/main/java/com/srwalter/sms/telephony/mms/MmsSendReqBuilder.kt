package com.srwalter.sms.telephony.mms

import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.model.AttachmentDraft
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * Binary m-send-req PDU (OMA-TS-MMS-ENC / WSP style) for HTTP POST to MMSC.
 *
 * Structure mirrors AOSP PduComposer enough for text + image parts with
 * application/vnd.wap.multipart.mixed body.
 */
object MmsSendReqBuilder {

    private const val X_MMS_MESSAGE_TYPE = 0x8C
    private const val MESSAGE_TYPE_SEND_REQ = 0x80
    private const val X_MMS_TRANSACTION_ID = 0x98
    private const val X_MMS_MMS_VERSION = 0x8D
    private const val MMS_VERSION_1_2 = 0x92
    private const val FROM = 0x89
    private const val TO = 0x97
    private const val SUBJECT = 0x96
    private const val CONTENT_TYPE = 0x84
    private const val DATE = 0x85
    private const val DELIVERY_REPORT = 0x86
    private const val READ_REPORT = 0x90
    private const val PRIORITY = 0x8F
    private const val MESSAGE_CLASS = 0x8A

    // WSP well-known content types (short-integer form = value | 0x80)
    private const val CT_TEXT_PLAIN = 0x83 // 0x03
    private const val CT_IMAGE_JPEG = 0x9E // 0x1E
    private const val CT_IMAGE_GIF = 0x9D // 0x1D
    private const val CT_IMAGE_PNG = 0xA0 // 0x20? actually png is 0x20 → 0xA0
    private const val CT_MULTIPART_MIXED = 0xA3 // 0x23

    fun build(
        recipients: List<String>,
        subject: String?,
        body: String,
        parts: List<AttachmentDraft>,
        transactionId: String = "T${UUID.randomUUID().toString().replace("-", "").take(12)}",
    ): ByteArray {
        val out = ByteArrayOutputStream()

        out.write(X_MMS_MESSAGE_TYPE)
        out.write(MESSAGE_TYPE_SEND_REQ)

        out.write(X_MMS_TRANSACTION_ID)
        writeTextString(out, transactionId)

        out.write(X_MMS_MMS_VERSION)
        out.write(MMS_VERSION_1_2)

        // From: Insert-address-token (let MMSC fill MSISDN)
        out.write(FROM)
        out.write(0x01) // Value-length = 1
        out.write(0x81) // Insert-address-token

        for (raw in recipients) {
            val e164 = PhoneNormalize.normalize(raw)
            if (e164.isBlank()) continue
            out.write(TO)
            writeEncodedStringAddress(out, e164)
        }

        if (!subject.isNullOrBlank()) {
            out.write(SUBJECT)
            writeEncodedString(out, subject)
        }

        out.write(MESSAGE_CLASS)
        out.write(0x80) // Personal
        out.write(PRIORITY)
        out.write(0x81) // Normal
        out.write(DELIVERY_REPORT)
        out.write(0x81) // No
        out.write(READ_REPORT)
        out.write(0x81) // No

        out.write(DATE)
        writeLongInteger(out, System.currentTimeMillis() / 1000L)

        val bodyParts = buildBodyParts(body, parts)

        // Content-Type: application/vnd.wap.multipart.mixed (short-integer)
        out.write(CONTENT_TYPE)
        out.write(CT_MULTIPART_MIXED)

        // Multipart body: nEntries + parts
        writeUintvar(out, bodyParts.size)
        bodyParts.forEachIndexed { index, part ->
            writeMultipartEntry(out, part.contentType, part.data, index, part.name)
        }

        return out.toByteArray()
    }

    private data class BodyPart(val contentType: String, val data: ByteArray, val name: String)

    private fun buildBodyParts(body: String, parts: List<AttachmentDraft>): List<BodyPart> {
        val list = ArrayList<BodyPart>()
        if (body.isNotBlank()) {
            list += BodyPart("text/plain", body.toByteArray(Charsets.UTF_8), "text_0.txt")
        }
        parts.forEachIndexed { i, p ->
            val data = runCatching { File(p.localPath).readBytes() }.getOrNull() ?: return@forEachIndexed
            if (data.isEmpty()) return@forEachIndexed
            list += BodyPart(p.contentType, data, p.fileName.ifBlank { "part$i" })
        }
        if (list.isEmpty()) {
            list += BodyPart("text/plain", ByteArray(0), "empty.txt")
        }
        return list
    }

    /**
     * WSP multipart entry: HeadersLen, DataLen, Headers, Data.
     * Headers start with Content-Type value (no field name).
     */
    private fun writeMultipartEntry(
        out: ByteArrayOutputStream,
        contentType: String,
        data: ByteArray,
        index: Int,
        name: String,
    ) {
        val headers = ByteArrayOutputStream()
        writePartContentType(headers, contentType)
        // Content-Location (well-known 0x8E in some stacks as 0x0E|0x80) — use text param via name
        // Content-ID as well-known 0x40 → 0xC0, value = Quoted-string
        headers.write(0xC0)
        writeQuotedString(headers, "part$index")
        // Content-Location 0x0E → 0x8E
        headers.write(0x8E)
        writeTextString(headers, name)

        val headerBytes = headers.toByteArray()
        writeUintvar(out, headerBytes.size)
        writeUintvar(out, data.size)
        out.write(headerBytes)
        out.write(data)
    }

    private fun writePartContentType(out: ByteArrayOutputStream, contentType: String) {
        val short = when (contentType.lowercase()) {
            "text/plain" -> CT_TEXT_PLAIN
            "image/jpeg", "image/jpg" -> CT_IMAGE_JPEG
            "image/gif" -> CT_IMAGE_GIF
            "image/png" -> CT_IMAGE_PNG
            else -> null
        }
        if (short != null) {
            out.write(short)
        } else {
            // Extension-media = *TEXT End-of-string
            writeTextString(out, contentType)
        }
    }

    /** Encoded-string-value as Text-string for To/From when no charset. */
    private fun writeEncodedString(out: ByteArrayOutputStream, value: String) {
        writeTextString(out, value)
    }

    /** To address as Text-string "nationalOrE164/TYPE=PLMN" (AOSP EncodedStringValue style). */
    private fun writeEncodedStringAddress(out: ByteArrayOutputStream, e164: String) {
        val digits = e164.removePrefix("+").filter { it.isDigit() }
        val addr = if (digits.isNotEmpty()) "$digits/TYPE=PLMN" else e164
        writeTextString(out, addr)
    }

    private fun writeTextString(out: ByteArrayOutputStream, value: String) {
        // Quote if first byte would be > 127
        val bytes = value.toByteArray(Charsets.US_ASCII)
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) > 127) {
            out.write(0x7F)
        }
        out.write(bytes)
        out.write(0)
    }

    private fun writeQuotedString(out: ByteArrayOutputStream, value: String) {
        out.write('"'.code)
        out.write(value.toByteArray(Charsets.US_ASCII))
        out.write(0)
    }

    private fun writeLongInteger(out: ByteArrayOutputStream, value: Long) {
        val bytes = ArrayList<Byte>()
        var v = value
        do {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        } while (v > 0)
        out.write(bytes.size)
        bytes.forEach { out.write(it.toInt() and 0xFF) }
    }

    private fun writeUintvar(out: ByteArrayOutputStream, value: Int) {
        var v = value
        val stack = ArrayList<Int>()
        stack.add(v and 0x7F)
        v = v ushr 7
        while (v > 0) {
            stack.add(0, (v and 0x7F) or 0x80)
            v = v ushr 7
        }
        stack.forEach { out.write(it) }
    }
}
