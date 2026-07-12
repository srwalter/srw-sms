package com.srwalter.sms.telephony.mms

/**
 * Parse m-send-conf Response-Status from MMSC HTTP body.
 * OMA-TS-MMS-ENC: X-Mms-Response-Status well-known 0x92.
 */
object MmsSendConfParser {

    const val RESPONSE_STATUS_OK = 0x80
    private const val X_MMS_MESSAGE_TYPE = 0x8C
    private const val MESSAGE_TYPE_SEND_CONF = 0x81
    private const val X_MMS_RESPONSE_STATUS = 0x92
    private const val X_MMS_TRANSACTION_ID = 0x98

    data class Result(
        val isSendConf: Boolean,
        val responseStatus: Int?,
        val transactionId: String?,
        val ok: Boolean,
        val detail: String,
    )

    fun parse(bytes: ByteArray?): Result {
        if (bytes == null || bytes.isEmpty()) {
            return Result(false, null, null, false, "empty_sendconf")
        }
        var i = 0
        var messageType: Int? = null
        var responseStatus: Int? = null
        var transactionId: String? = null
        var guard = 0
        while (i < bytes.size && guard++ < 64) {
            val field = bytes[i].toInt() and 0xFF
            if (field < 0x80) {
                i++
                continue
            }
            i++
            when (field) {
                X_MMS_MESSAGE_TYPE -> {
                    if (i < bytes.size) {
                        messageType = bytes[i].toInt() and 0xFF
                        i++
                    }
                }
                X_MMS_RESPONSE_STATUS -> {
                    if (i < bytes.size) {
                        responseStatus = bytes[i].toInt() and 0xFF
                        i++
                    }
                }
                X_MMS_TRANSACTION_ID -> {
                    val (s, ni) = readTextString(bytes, i)
                    transactionId = s
                    i = ni
                }
                else -> {
                    // Skip common short-integer / text values best-effort
                    if (i >= bytes.size) break
                    val b = bytes[i].toInt() and 0xFF
                    i = when {
                        b > 127 -> i + 1
                        b < 31 -> i + 1 + b
                        b == 31 -> {
                            val (_, after) = readUintvar(bytes, i + 1)
                            after
                        }
                        else -> readTextString(bytes, i).second
                    }
                }
            }
            if (responseStatus != null && messageType != null) break
        }

        // Fallback scan for 0x92 followed by status octet
        if (responseStatus == null) {
            for (j in 0 until bytes.size - 1) {
                if ((bytes[j].toInt() and 0xFF) == X_MMS_RESPONSE_STATUS) {
                    responseStatus = bytes[j + 1].toInt() and 0xFF
                    break
                }
            }
        }

        val isConf = messageType == MESSAGE_TYPE_SEND_CONF || responseStatus != null
        val ok = responseStatus == RESPONSE_STATUS_OK
        val detail = when {
            responseStatus == null && bytes.isNotEmpty() ->
                // Some MMSCs return empty body on success — treat ambiguous non-empty without status carefully
                "no_response_status_len=${bytes.size}"
            responseStatus == RESPONSE_STATUS_OK -> "ok"
            responseStatus != null -> "response_status=0x${responseStatus.toString(16)}"
            else -> "unrecognized_sendconf"
        }
        return Result(
            isSendConf = isConf,
            responseStatus = responseStatus,
            transactionId = transactionId,
            ok = ok,
            detail = detail,
        )
    }

    /**
     * Whether HTTP body means the MMSC accepted the message.
     * - Explicit Response-Status Ok → true
     * - Empty body (some carriers) after HTTP 2xx → true (caller already checked HTTP)
     * - Explicit error status → false
     * - Non-empty without status → false (safer than false-positive local "sent")
     */
    fun isAccepted(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.isEmpty()) return true
        val r = parse(bytes)
        if (r.responseStatus != null) return r.ok
        // Non-empty opaque body without status: do not claim success
        return false
    }

    private fun readTextString(bytes: ByteArray, start: Int): Pair<String?, Int> {
        if (start >= bytes.size) return null to start
        var i = start
        if ((bytes[i].toInt() and 0xFF) == 0x22) i++ // Quote
        val begin = i
        while (i < bytes.size && bytes[i] != 0.toByte()) i++
        val end = if (i < bytes.size) i else (begin + 64).coerceAtMost(bytes.size)
        val s = bytes.copyOfRange(begin, end).toString(Charsets.US_ASCII)
            .takeWhile { it.code in 32..126 }
        val next = if (i < bytes.size && bytes[i] == 0.toByte()) i + 1 else end
        return s.takeIf { it.isNotBlank() } to next
    }

    private fun readUintvar(bytes: ByteArray, start: Int): Pair<Long, Int> {
        var i = start
        var result = 0L
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            result = (result shl 7) or (b and 0x7F).toLong()
            i++
            if (b and 0x80 == 0) break
        }
        return result to i
    }
}
