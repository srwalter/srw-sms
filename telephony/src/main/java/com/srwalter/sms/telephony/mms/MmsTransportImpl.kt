package com.srwalter.sms.telephony.mms

import android.content.Context
import android.net.Network
import android.telephony.TelephonyManager
import android.util.Base64
import android.util.Log
import com.srwalter.sms.domain.MmsContentLocationPolicy
import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.model.MmsPending
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/**
 * MMS HTTP retrieve over a bound cellular/MMS network (PR13).
 * Stores raw RetrieveConf under files/mms/{id}/retrieveconf.bin.
 */
class MmsTransportImpl(
    private val context: Context,
    private val networkBinder: MmsNetworkBinder = MmsNetworkBinder(context),
    private val apnResolver: MmsApnResolver = MmsApnResolver(context),
    private val autoRetrieveOnRoaming: Boolean = false,
) : MmsTransport {

    override suspend fun download(pending: MmsPending): MmsDownloadResult = withContext(Dispatchers.IO) {
        val policy = MmsContentLocationPolicy.validate(pending.contentLocation)
        if (!policy.allowed) {
            return@withContext MmsDownloadResult.Failed("url_rejected:${policy.reason}", retryable = false)
        }

        if (isRoaming(pending.subscriptionId) && !autoRetrieveOnRoaming) {
            return@withContext MmsDownloadResult.NeedsUserConfirm("roaming_confirm_required")
        }

        val network = networkBinder.requestMmsNetwork()
            ?: return@withContext MmsDownloadResult.WaitingForMobileData("no_mms_network")

        val apn = apnResolver.resolve(pending.subscriptionId)
        Log.i(TAG, "download via network apn=${apn?.apnName} proxy=${apn?.proxyHost}:${apn?.proxyPort}")

        try {
            val bytes = httpGet(network, pending.contentLocation, apn)
            if (bytes.isEmpty()) {
                return@withContext MmsDownloadResult.Failed("empty_body", retryable = true)
            }
            if (bytes.size > MAX_BYTES) {
                return@withContext MmsDownloadResult.Failed("too_large:${bytes.size}", retryable = false)
            }
            val path = writeLocal(pending.id, bytes)
            MmsDownloadResult.Ok(bytes, path)
        } catch (t: Throwable) {
            Log.w(TAG, "download failed", t)
            MmsDownloadResult.Failed(t.message ?: "http_error", retryable = true)
        }
    }

    private fun isRoaming(subscriptionId: Int): Boolean {
        return try {
            val tm = context.getSystemService(TelephonyManager::class.java) ?: return false
            val subTm = if (subscriptionId >= 0) {
                tm.createForSubscriptionId(subscriptionId)
            } else {
                tm
            }
            subTm.isNetworkRoaming
        } catch (_: Exception) {
            false
        }
    }

    private fun httpGet(
        network: Network,
        contentLocation: String,
        apn: com.srwalter.sms.domain.ports.MmsApnInfo?,
    ): ByteArray {
        val url = URL(contentLocation)
        val proxy = if (!apn?.proxyHost.isNullOrBlank()) {
            val port = apn?.proxyPort?.takeIf { it > 0 } ?: 80
            Proxy(Proxy.Type.HTTP, InetSocketAddress(apn!!.proxyHost, port))
        } else {
            Proxy.NO_PROXY
        }

        val conn = (if (proxy == Proxy.NO_PROXY) {
            network.openConnection(url)
        } else {
            // Prefer bound network; fall back to default with explicit proxy if needed
            try {
                network.openConnection(url)
            } catch (_: Exception) {
                url.openConnection(proxy)
            }
        }) as HttpURLConnection

        conn.instanceFollowRedirects = false
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.requestMethod = "GET"
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty(
            "Accept",
            "*/*, application/vnd.wap.mms-message, application/vnd.wap.sic",
        )
        conn.setRequestProperty("Accept-Language", "en-US")
        conn.setRequestProperty("x-wap-profile", UA_PROF)

        if (!apn?.user.isNullOrBlank()) {
            val token = Base64.encodeToString(
                "${apn!!.user}:${apn.password.orEmpty()}".toByteArray(Charsets.ISO_8859_1),
                Base64.NO_WRAP,
            )
            conn.setRequestProperty("Proxy-Authorization", "Basic $token")
        }

        conn.connect()
        val code = conn.responseCode
        if (code !in 200..299) {
            val err = conn.errorStream?.readBytes()?.decodeToString()?.take(200)
            conn.disconnect()
            throw IllegalStateException("http_$code:${err.orEmpty()}")
        }
        val bytes = conn.inputStream.use { it.readBytes() }
        conn.disconnect()
        return bytes
    }

    private fun writeLocal(pendingId: Long, bytes: ByteArray): String {
        val dir = File(context.filesDir, "mms/$pendingId").apply { mkdirs() }
        val file = File(dir, "retrieveconf.bin")
        file.writeBytes(bytes)
        return file.absolutePath
    }

    companion object {
        private const val TAG = "MmsTransport"
        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val READ_TIMEOUT_MS = 90_000
        private const val MAX_BYTES = 2 * 1024 * 1024 // 2 MB safety cap for PR13 raw store
        private const val USER_AGENT = "Android-Mms/2.0"
        private const val UA_PROF =
            "http://www.google.com/oha/rdf/ua-profile-kila.xml"
    }
}
