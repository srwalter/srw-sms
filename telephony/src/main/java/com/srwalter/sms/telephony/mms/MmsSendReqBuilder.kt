package com.srwalter.sms.telephony.mms

import com.srwalter.sms.model.AttachmentDraft
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

/**
 * Minimal binary m-send-req PDU (PR15).
 * Enough for text + image parts over HTTP POST to MMSC.
 */
object MmsSendReqBuilder {

    private const val MESSAGE_TYPE = 0x8C
    private const val MESSAGE_TYPE_SEND_REQ = 0x80
    private const val TRANSACTION_ID = 0x98
    private const val MMS_VERSION = 0x8D
    private const val MMS_VERSION_1_2 = 0x92
    private const val TO = 0x97
    private const val SUBJECT = 0x96
    private const val CONTENT_TYPE = 0x84
    private const val FROM = 0x89
    private const val DATE = 0x85
    private const val DELIVERY_REPORT = 0x86
    private const val READ_REPORT = 0x90
    private const val PRIORITY = 0x8F
    private const val MESSAGE_CLASS = 0x8A

    fun build(
        recipients: List<String>,
        subject: String?,
        body: String,
        parts: List<AttachmentDraft>,
        transactionId: String = "T${UUID.randomUUID().toString().take(12)}",
    ): ByteArray {
        val out = ByteArrayOutputStream()
        // Headers
        out.write(MESSAGE_TYPE)
        out.write(MESSAGE_TYPE_SEND_REQ)
        out.write(TRANSACTION_ID)
        writeTextString(out, transactionId)
        out.write(MMS_VERSION)
        out.write(MMS_VERSION_1_2)

        // From insert-address-token (0x81 in address-present empty self)
        out.write(FROM)
        out.write(1) // value-length
        out.write(0x81) // insert-address-token

        for (r in recipients) {
            out.write(TO)
            writeEncodedAddress(out, r)
        }

        if (!subject.isNullOrBlank()) {
            out.write(SUBJECT)
            writeEncodedString(out, subject)
        }

        out.write(MESSAGE_CLASS)
        out.write(0x80) // personal
        out.write(PRIORITY)
        out.write(0x81) // normal
        out.write(DELIVERY_REPORT)
        out.write(0x81) // no
        out.write(READ_REPORT)
        out.write(0x81) // no

        // Date (absolute)
        val nowSec = System.currentTimeMillis() / 1000L
        out.write(DATE)
        writeLongInteger(out, nowSec)

        // Body parts
        val bodyParts = ArrayList<Pair<String, ByteArray>>()
        if (body.isNotBlank()) {
            bodyParts += "text/plain" to body.toByteArray(Charsets.UTF_8)
        }
        parts.forEach { p ->
            val data = runCatching { File(p.localPath).readBytes() }.getOrNull() ?: return@forEach
            bodyParts += p.contentType to data
        }
        if (bodyParts.isEmpty()) {
            bodyParts += "text/plain" to ByteArray(0)
        }

        // Content-Type: application/vnd.wap.multipart.mixed with nEntries
        out.write(CONTENT_TYPE)
        // Constrained media short integer for application/vnd.wap.multipart.mixed = 0xA3
        // Or text form — use expanded:
        writeContentTypeMultipartMixed(out, bodyParts.size)

        // Multipart: nEntries then each part
        writeUintvar(out, bodyParts.size)
        bodyParts.forEachIndexed { index, (ct, data) ->
            writePart(out, ct, data, index)
        }

        return out.toByteArray()
    }

    private fun writePart(out: ByteArrayOutputStream, contentType: String, data: ByteArray, index: Int) {
        val headers = ByteArrayOutputStream()
        // Content-Type as text-string
        writeTextString(headers, contentType)
        // Content-ID
        headers.write(0xC0) // Content-ID well-known in WSP for multiparts sometimes as text
        writeTextString(headers, "<part$index>")

        val headerBytes = headers.toByteArray()
        // headersLen, dataLen
        writeUintvar(out, headerBytes.size)
        writeUintvar(out, data.size)
        out.write(headerBytes)
        out.write(data)
    }

    private fun writeContentTypeMultipartMixed(out: ByteArrayOutputStream, nParts: Int) {
        // Value-length + media type text
        val media = "application/vnd.wap.multipart.mixed".toByteArray(Charsets.ISO_8859_1)
        // length = media + null
        val len = media.size + 1
        if (len < 31) {
            out.write(len)
        } else {
            out.write(31)
            writeUintvar(out, len)
        }
        out.write(media)
        out.write(0)
    }

    private fun writeEncodedAddress(out: ByteArrayOutputStream, address: String) {
        val addr = if (address.contains("/TYPE=")) address else "$address/TYPE=PLMN"
        val bytes = addr.toByteArray(Charsets.ISO_8859_1)
        // value-length = 1 (address-present) + text + null  — simplified as text-string only
        writeTextString(out, addr)
    }

    private fun writeEncodedString(out: ByteArrayOutputStream, value: String) {
        writeTextString(out, value)
    }

    private fun writeTextString(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.ISO_8859_1)
        out.write(bytes)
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
        bytes.forEach { out.write(it.toInt()) }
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
