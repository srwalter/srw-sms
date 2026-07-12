package com.srwalter.sms.telephony.mms

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Base64
import android.util.Log
import com.srwalter.sms.domain.MmsContentLocationPolicy
import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.model.MmsPending
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import kotlin.coroutines.resume

/**
 * MMS HTTP retrieve over a bound cellular/MMS network (PR13).
 *
 * Prefers [SmsManager.downloadMultimediaMessage] (carrier stack handles APN/proxy),
 * falls back to manual HTTP with process network bind + APN proxy.
 */
class MmsTransportImpl(
    private val context: Context,
    private val networkBinder: MmsNetworkBinder = MmsNetworkBinder(context),
    private val apnResolver: MmsApnResolver = MmsApnResolver(context),
    private val autoRetrieveOnRoaming: Boolean = false,
) : MmsTransport {

    override suspend fun download(
        pending: MmsPending,
        allowRoaming: Boolean,
    ): MmsDownloadResult = withContext(Dispatchers.IO) {
        val policy = MmsContentLocationPolicy.validate(pending.contentLocation)
        if (!policy.allowed) {
            return@withContext MmsDownloadResult.Failed("url_rejected:${policy.reason}", retryable = false)
        }

        if (isRoaming(pending.subscriptionId) && !autoRetrieveOnRoaming && !allowRoaming) {
            return@withContext MmsDownloadResult.NeedsUserConfirm("roaming_confirm_required")
        }

        val downloadUrl = maybeAppendTransactionId(
            pending.contentLocation,
            pending.transactionId,
            pending.subscriptionId,
        )
        Log.i(TAG, "download pending=${pending.id} url=${downloadUrl.take(120)}")

        // 1) System telephony stack (preferred)
        val systemBytes = runCatching {
            downloadViaSmsManager(downloadUrl, pending)
        }.onFailure {
            Log.w(TAG, "SmsManager download failed, will try HTTP", it)
        }.getOrNull()

        if (systemBytes != null && systemBytes.isNotEmpty()) {
            if (systemBytes.size > MAX_BYTES) {
                return@withContext MmsDownloadResult.Failed("too_large:${systemBytes.size}", retryable = false)
            }
            val path = writeLocal(pending.id, systemBytes)
            Log.i(TAG, "SmsManager download ok bytes=${systemBytes.size}")
            return@withContext MmsDownloadResult.Ok(systemBytes, path)
        }

        // 2) Manual HTTP over bound MMS/cellular network
        val network = networkBinder.requestMmsNetwork()
            ?: return@withContext MmsDownloadResult.WaitingForMobileData("no_mms_network")

        val apn = apnResolver.resolve(pending.subscriptionId)
        Log.i(TAG, "HTTP download apn=${apn?.apnName} proxy=${apn?.proxyHost}:${apn?.proxyPort}")

        try {
            val bytes = httpGet(network, downloadUrl, apn)
            if (bytes.isEmpty()) {
                return@withContext MmsDownloadResult.Failed("empty_body", retryable = true)
            }
            if (bytes.size > MAX_BYTES) {
                return@withContext MmsDownloadResult.Failed("too_large:${bytes.size}", retryable = false)
            }
            val path = writeLocal(pending.id, bytes)
            MmsDownloadResult.Ok(bytes, path)
        } catch (t: Throwable) {
            Log.w(TAG, "HTTP download failed", t)
            val detail = cleartextHint(t) ?: (t.message ?: "http_error")
            // Cleartext blocks are config bugs (not retryable until app allows HTTP).
            val retryable = cleartextHint(t) == null
            MmsDownloadResult.Failed(detail, retryable = retryable)
        }
    }

    private fun cleartextHint(t: Throwable): String? {
        val chain = generateSequence(t) { it.cause }.mapNotNull { it.message }.joinToString(" ")
        if (chain.contains("Cleartext HTTP traffic", ignoreCase = true) ||
            chain.contains("CLEARTEXT", ignoreCase = true)
        ) {
            return "cleartext_blocked: carrier MMSC uses HTTP; enable networkSecurityConfig cleartext"
        }
        return null
    }

    private fun maybeAppendTransactionId(url: String, transactionId: String, subscriptionId: Int): String {
        if (transactionId.isBlank()) return url
        return try {
            val sm = smsManager(subscriptionId)
            val cfg: Bundle = sm.carrierConfigValues ?: return url
            val append = cfg.getBoolean(SmsManager.MMS_CONFIG_APPEND_TRANSACTION_ID, false)
            if (!append) return url
            if (url.contains(transactionId)) return url
            if (url.contains("?")) {
                "$url&$transactionId"
            } else {
                // Common carrier pattern: append to path
                url.trimEnd('/') + "/" + transactionId.trimStart('/')
            }
        } catch (_: Exception) {
            url
        }
    }

    private fun smsManager(subscriptionId: Int): SmsManager {
        return if (subscriptionId >= 0) {
            SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
        } else {
            SmsManager.getDefault()
        }
    }

    /**
     * Use platform MmsService to retrieve PDU into a placeholder content://mms row,
     * then read the raw body if available, else reconstruct from parts.
     */
    private suspend fun downloadViaSmsManager(contentLocation: String, pending: MmsPending): ByteArray? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
            put(Telephony.Mms.CONTENT_LOCATION, contentLocation)
            put(Telephony.Mms.TRANSACTION_ID, pending.transactionId)
            put(Telephony.Mms.READ, 0)
            put(Telephony.Mms.SEEN, 0)
            put(Telephony.Mms.DATE, pending.receivedAtEpochMs / 1000L)
            put(Telephony.Mms.MESSAGE_TYPE, 130) // Notification Ind placeholder until filled
            if (pending.subscriptionId >= 0) {
                put(Telephony.Mms.SUBSCRIPTION_ID, pending.subscriptionId)
            }
        }
        val destUri = resolver.insert(Telephony.Mms.Inbox.CONTENT_URI, values)
            ?: resolver.insert(Telephony.Mms.CONTENT_URI, values)
            ?: return null

        val action = "${context.packageName}.MMS_DOWNLOADED_${pending.id}"
        val resultCode = withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
            awaitDownloadResult(action) {
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(context, pending.id.toInt() and 0x7FFFFFFF, Intent(action), flags)
                smsManager(pending.subscriptionId).downloadMultimediaMessage(
                    context,
                    contentLocation,
                    destUri,
                    /* configOverrides */ null,
                    pi,
                )
            }
        }

        if (resultCode == null) {
            Log.w(TAG, "SmsManager download timed out")
            runCatching { resolver.delete(destUri, null, null) }
            return null
        }
        if (resultCode != android.app.Activity.RESULT_OK) {
            Log.w(TAG, "SmsManager download resultCode=$resultCode")
            // Keep row for debugging? delete to avoid orphan notifications
            runCatching { resolver.delete(destUri, null, null) }
            return null
        }

        // Prefer reading raw PDU if stored; else stitch part bodies
        val bytes = readDownloadedPdu(destUri)
        if (bytes == null || bytes.isEmpty()) {
            Log.w(TAG, "SmsManager download ok but empty body at $destUri")
            return null
        }
        // Leave the telephony row — IngestDownloadedMmsUseCase will also write;
        // delete placeholder to avoid duplicates, Room is SoT for UX.
        runCatching { resolver.delete(destUri, null, null) }
        return bytes
    }

    private suspend fun awaitDownloadResult(action: String, start: () -> Unit): Int =
        suspendCancellableCoroutine { cont ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    try {
                        context.unregisterReceiver(this)
                    } catch (_: Exception) {
                    }
                    if (cont.isActive) cont.resume(resultCode)
                }
            }
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("UnspecifiedRegisterReceiverFlag")
                    context.registerReceiver(receiver, IntentFilter(action))
                }
                start()
            } catch (t: Throwable) {
                try {
                    context.unregisterReceiver(receiver)
                } catch (_: Exception) {
                }
                cont.resume(android.app.Activity.RESULT_CANCELED)
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation {
                try {
                    context.unregisterReceiver(receiver)
                } catch (_: Exception) {
                }
            }
        }

    private fun readDownloadedPdu(messageUri: Uri): ByteArray? {
        // Some stacks store full PDU as a part with content-type application/vnd.wap.mms-message
        val id = messageUri.lastPathSegment ?: return null
        val partUri = Uri.parse("content://mms/part")
        return try {
            context.contentResolver.query(
                partUri,
                arrayOf(Telephony.Mms.Part._ID, Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part._DATA, Telephony.Mms.Part.TEXT),
                "${Telephony.Mms.Part.MSG_ID}=?",
                arrayOf(id),
                null,
            )?.use { c ->
                val chunks = ArrayList<ByteArray>()
                val idIdx = c.getColumnIndex(Telephony.Mms.Part._ID)
                val typeIdx = c.getColumnIndex(Telephony.Mms.Part.CONTENT_TYPE)
                val textIdx = c.getColumnIndex(Telephony.Mms.Part.TEXT)
                while (c.moveToNext()) {
                    val type = if (typeIdx >= 0) c.getString(typeIdx).orEmpty() else ""
                    val partId = if (idIdx >= 0) c.getLong(idIdx) else -1L
                    if (type.startsWith("text/")) {
                        val text = if (textIdx >= 0) c.getString(textIdx) else null
                        if (!text.isNullOrEmpty()) chunks += text.toByteArray(Charsets.UTF_8)
                    } else if (partId >= 0) {
                        val pUri = Uri.parse("content://mms/part/$partId")
                        val bytes = context.contentResolver.openInputStream(pUri)?.use { it.readBytes() }
                        if (bytes != null && bytes.isNotEmpty()) chunks += bytes
                    }
                }
                if (chunks.isEmpty()) null else {
                    // If single binary part that looks like full RetrieveConf, use it
                    chunks.firstOrNull { it.size > 32 && (it[0].toInt() and 0xFF) == 0x8C }
                        ?: // Otherwise wrap is not possible — return first image/binary or all concatenated with markers
                        chunks.maxByOrNull { it.size }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "readDownloadedPdu failed", t)
            null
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
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val previous = if (Build.VERSION.SDK_INT >= 23) {
            cm.boundNetworkForProcess
        } else {
            null
        }
        try {
            cm.bindProcessToNetwork(network)

            val url = URL(contentLocation)
            val proxyHost = apn?.proxyHost?.takeIf { it.isNotBlank() }
            val proxyPort = apn?.proxyPort?.takeIf { it > 0 } ?: 80
            val conn = if (proxyHost != null) {
                // Critical: many carriers require HTTP proxy on MMS APN.
                // Bind process to network first, then open via explicit Proxy.
                val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyHost, proxyPort))
                url.openConnection(proxy) as HttpURLConnection
            } else {
                network.openConnection(url) as HttpURLConnection
            }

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
        } finally {
            try {
                cm.bindProcessToNetwork(previous)
            } catch (_: Exception) {
            }
        }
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
        private const val DOWNLOAD_TIMEOUT_MS = 120_000L
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val USER_AGENT = "Android-Mms/2.0"
        private const val UA_PROF =
            "http://www.google.com/oha/rdf/ua-profile-kila.xml"
    }
}
