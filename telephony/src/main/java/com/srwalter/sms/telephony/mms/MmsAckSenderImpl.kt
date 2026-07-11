package com.srwalter.sms.telephony.mms

import android.content.Context
import android.util.Log
import com.srwalter.sms.domain.ports.MmsAckSender
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * Best-effort NotifyRespInd after successful retrieve (PR14).
 * Soft-fail: carriers may require this, but we never fail the download path on ACK errors.
 */
class MmsAckSenderImpl(
    private val context: Context,
    private val networkBinder: MmsNetworkBinder = MmsNetworkBinder(context),
) : MmsAckSender {

    override suspend fun sendNotifyResp(
        contentLocation: String,
        transactionId: String,
        subscriptionId: Int,
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val network = networkBinder.requestMmsNetwork(timeoutMs = 10_000L) ?: return@withContext false
            // Minimal NotifyRespInd PDU (message-type + transaction-id + status=retrieved)
            val pdu = buildNotifyRespInd(transactionId)
            val url = URL(contentLocation)
            val conn = network.openConnection(url) as HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/vnd.wap.mms-message")
            conn.setRequestProperty("User-Agent", "Android-Mms/2.0")
            conn.outputStream.use { it.write(pdu) }
            val code = conn.responseCode
            conn.disconnect()
            val ok = code in 200..299
            if (!ok) Log.i(TAG, "NotifyResp HTTP $code for tx=$transactionId")
            ok
        } catch (t: Throwable) {
            Log.i(TAG, "NotifyResp soft-fail: ${t.message}")
            false
        }
    }

    /**
     * Extremely small binary NotifyRespInd:
     * X-Mms-Message-Type: m-notifyresp-ind (0x8C 0x83)
     * X-Mms-Transaction-Id: text
     * X-Mms-MMS-Version: 1.2 (0x8D 0x92)
     * X-Mms-Status: retrieved (0x95 0x81)
     */
    private fun buildNotifyRespInd(transactionId: String): ByteArray {
        val tx = transactionId.toByteArray(Charsets.ISO_8859_1)
        val out = ArrayList<Byte>(16 + tx.size)
        out += 0x8C.toByte() // Message-Type
        out += 0x83.toByte() // m-notifyresp-ind
        out += 0x98.toByte() // Transaction-Id
        out.addAll(tx.toList())
        out += 0x00.toByte() // null terminator
        out += 0x8D.toByte() // MMS-Version
        out += 0x92.toByte() // 1.2
        out += 0x95.toByte() // Status
        out += 0x81.toByte() // retrieved
        return out.toByteArray()
    }

    companion object {
        private const val TAG = "MmsAckSender"
    }
}
