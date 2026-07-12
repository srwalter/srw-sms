package com.srwalter.sms.telephony.mms

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.srwalter.sms.domain.MmsContentLocationPolicy
import com.srwalter.sms.domain.ports.MmsApnInfo
import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.domain.ports.MmsSendRequest
import com.srwalter.sms.domain.ports.MmsSendResult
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
 * MMS HTTP retrieve/send over a bound cellular/MMS network (PR13–15).
 *
 * Prefers [SmsManager] multimedia APIs (carrier stack handles APN/proxy),
 * falls back to manual HTTP with a **held** MMS network lease + APN proxy.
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

        if (!hasInternetPermission()) {
            return@withContext MmsDownloadResult.Failed(
                INTERNET_PERMISSION_DENIED,
                retryable = false,
            )
        }

        if (isRoaming(pending.subscriptionId) && !autoRetrieveOnRoaming && !allowRoaming) {
            return@withContext MmsDownloadResult.NeedsUserConfirm("roaming_confirm_required")
        }

        if (isVpnActive()) {
            Log.w(TAG, "VPN is active — MMS APN bind may fail; prefer disabling VPN for retrieve")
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

        // 2) Manual HTTP — hold MMS network for the entire transfer (avoids EPERM)
        val lease = networkBinder.acquireMmsNetwork()
            ?: return@withContext MmsDownloadResult.WaitingForMobileData("no_mms_network")

        lease.use { held ->
            val apn = apnResolver.resolve(pending.subscriptionId)
            Log.i(
                TAG,
                "HTTP download network=${held.network} apn=${apn?.apnName} " +
                    "proxy=${apn?.proxyHost}:${apn?.proxyPort}",
            )
            try {
                val bytes = httpGet(held.network, downloadUrl, apn)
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
                val detail = classifyHttpError(t)
                MmsDownloadResult.Failed(detail.message, retryable = detail.retryable)
            }
        }
    }

    override suspend fun send(request: MmsSendRequest): MmsSendResult = withContext(Dispatchers.IO) {
        if (!hasInternetPermission()) {
            return@withContext MmsSendResult.Failed(INTERNET_PERMISSION_DENIED, retryable = false)
        }
        if (request.recipients.isEmpty()) {
            return@withContext MmsSendResult.Failed("no_recipients", retryable = false)
        }

        val subId = if (request.subscriptionId >= 0) {
            request.subscriptionId
        } else {
            try {
                android.telephony.SubscriptionManager.getDefaultSmsSubscriptionId()
            } catch (_: Exception) {
                -1
            }
        }

        // 1) System send when we have a provider outbox row
        val providerId = request.providerMmsId
        if (providerId != null) {
            val systemOk = runCatching {
                sendViaSmsManager(providerId, subId)
            }.onFailure {
                Log.w(TAG, "SmsManager send failed, will try HTTP", it)
            }.getOrNull()
            if (systemOk == true) {
                moveProviderToSent(providerId)
                return@withContext MmsSendResult.Ok(providerId)
            }
            Log.w(TAG, "SmsManager send not OK (result=$systemOk); falling back to HTTP")
        }

        // 2) HTTP POST SendReq to MMSC via held network + proxy; require SendConf Ok
        val lease = networkBinder.acquireMmsNetwork()
            ?: return@withContext MmsSendResult.WaitingForMobileData("no_mms_network")

        lease.use { held ->
            val apn = apnResolver.resolve(subId)
                ?: guessAttApnIfNeeded("http://mmsc.mobile.att.net/")
            val mmsc = apn?.mmsc?.takeIf { it.isNotBlank() }
                ?: return@withContext MmsSendResult.Failed("no_mmsc_in_apn", retryable = false)
            Log.i(TAG, "HTTP send mmsc=$mmsc proxy=${apn?.proxyHost}:${apn?.proxyPort} sub=$subId")
            try {
                val pdu = MmsSendReqBuilder.build(
                    recipients = request.recipients,
                    subject = request.subject,
                    body = request.body,
                    parts = request.parts,
                )
                Log.i(TAG, "SendReq pduBytes=${pdu.size} head=${pdu.take(12).joinToString(" ") { "%02x".format(it) }}")
                val confBytes = httpPost(held.network, mmsc, pdu, apn)
                val conf = MmsSendConfParser.parse(confBytes)
                Log.i(TAG, "SendConf parse ok=${conf.ok} detail=${conf.detail} status=${conf.responseStatus}")
                if (!MmsSendConfParser.isAccepted(confBytes)) {
                    return@withContext MmsSendResult.Failed(
                        "mmsc_rejected:${conf.detail}",
                        retryable = conf.responseStatus == null ||
                            (conf.responseStatus != null && conf.responseStatus >= 0xC0),
                    )
                }
                request.providerMmsId?.let { moveProviderToSent(it) }
                MmsSendResult.Ok(request.providerMmsId)
            } catch (t: Throwable) {
                Log.w(TAG, "HTTP send failed", t)
                val detail = classifyHttpError(t)
                MmsSendResult.Failed(detail.message, retryable = detail.retryable)
            }
        }
    }

    private suspend fun sendViaSmsManager(providerMmsId: Long, subscriptionId: Int): Boolean {
        // Prefer outbox URI so MmsService composes from the correct box
        val uri = Uri.withAppendedPath(Telephony.Mms.Outbox.CONTENT_URI, providerMmsId.toString())
            .takeIf { uriExists(it) }
            ?: Uri.withAppendedPath(Telephony.Mms.CONTENT_URI, providerMmsId.toString())
        val action = "${context.packageName}.MMS_SENT_$providerMmsId"
        val result = withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
            awaitSendResult(action) {
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_MUTABLE else 0
                val pi = PendingIntent.getBroadcast(
                    context,
                    providerMmsId.toInt() and 0x7FFFFFFF,
                    Intent(action),
                    flags,
                )
                smsManager(subscriptionId).sendMultimediaMessage(
                    context,
                    uri,
                    /* locationUrl */ null, // use APN MMSC
                    /* configOverrides */ null,
                    pi,
                )
            }
        }
        Log.i(
            TAG,
            "SmsManager send resultCode=${result?.resultCode} httpStatus=${result?.httpStatus} " +
                "uri=$uri mmsId=$providerMmsId",
        )
        return result?.resultCode == android.app.Activity.RESULT_OK
    }

    private data class SendIntentResult(val resultCode: Int, val httpStatus: Int)

    private suspend fun awaitSendResult(action: String, start: () -> Unit): SendIntentResult =
        suspendCancellableCoroutine { cont ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    val http = intent?.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, -1) ?: -1
                    try {
                        context.unregisterReceiver(this)
                    } catch (_: Exception) {
                    }
                    if (cont.isActive) cont.resume(SendIntentResult(resultCode, http))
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
                cont.resume(SendIntentResult(android.app.Activity.RESULT_CANCELED, -1))
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation {
                try {
                    context.unregisterReceiver(receiver)
                } catch (_: Exception) {
                }
            }
        }

    private fun uriExists(uri: Uri): Boolean {
        return try {
            context.contentResolver.query(uri, arrayOf(Telephony.Mms._ID), null, null, null)
                ?.use { it.moveToFirst() } == true
        } catch (_: Exception) {
            false
        }
    }

    private fun moveProviderToSent(providerMmsId: Long) {
        try {
            val values = ContentValues().apply {
                put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_SENT)
            }
            val n = context.contentResolver.update(
                Uri.withAppendedPath(Telephony.Mms.CONTENT_URI, providerMmsId.toString()),
                values,
                null,
                null,
            )
            Log.i(TAG, "Moved mms/$providerMmsId to sent (rows=$n)")
        } catch (t: Throwable) {
            Log.w(TAG, "moveProviderToSent failed", t)
        }
    }

    private fun httpPost(
        network: Network,
        mmsc: String,
        body: ByteArray,
        apn: MmsApnInfo?,
    ): ByteArray {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val previous = if (Build.VERSION.SDK_INT >= 23) cm.boundNetworkForProcess else null
        val bound = try {
            cm.bindProcessToNetwork(network)
            true
        } catch (_: Throwable) {
            false
        }
        try {
            val url = URL(mmsc)
            val proxyHost = apn?.proxyHost?.takeIf { it.isNotBlank() }
            val proxyPort = apn?.proxyPort?.takeIf { it > 0 } ?: 80
            val proxy = if (proxyHost != null) {
                val addr = resolveProxyAddress(network, proxyHost, proxyPort)
                Proxy(Proxy.Type.HTTP, addr)
            } else {
                null
            }
            val conn = openConn(network, url, proxy, bound, CONNECT_TIMEOUT_MS)
            conn.doOutput = true
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/vnd.wap.mms-message")
            conn.setRequestProperty("Accept", "*/*, application/vnd.wap.mms-message")
            conn.setRequestProperty("Content-Length", body.size.toString())
            applyMmsHeaders(conn, apn)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.readBytes()?.decodeToString()?.take(200)
                conn.disconnect()
                throw IllegalStateException("http_$code:${err.orEmpty()}")
            }
            val resp = runCatching { conn.inputStream.use { it.readBytes() } }.getOrDefault(ByteArray(0))
            conn.disconnect()
            Log.i(TAG, "HTTP POST mmsc response code=$code bytes=${resp.size}")
            return resp
        } finally {
            if (bound) {
                try {
                    cm.bindProcessToNetwork(previous)
                } catch (_: Exception) {
                }
            }
        }
    }

    private data class ClassifiedError(val message: String, val retryable: Boolean)

    private fun hasInternetPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.INTERNET) ==
            PackageManager.PERMISSION_GRANTED

    private fun isVpnActive(): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            cm.activeNetwork?.let { n ->
                cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            } ?: false
        } catch (_: Exception) {
            false
        }
    }

    private fun classifyHttpError(t: Throwable): ClassifiedError {
        val chain = generateSequence(t) { it.cause }.mapNotNull { it.message }.joinToString(" ")
        return when {
            !hasInternetPermission() ->
                ClassifiedError(INTERNET_PERMISSION_DENIED, retryable = false)
            chain.contains("Cleartext HTTP traffic", ignoreCase = true) ||
                chain.contains("CLEARTEXT", ignoreCase = true) ->
                ClassifiedError(
                    "cleartext_blocked: carrier MMSC uses HTTP; enable networkSecurityConfig cleartext",
                    retryable = false,
                )
            chain.contains("EPERM", ignoreCase = true) ||
                chain.contains("Operation not permitted", ignoreCase = true) ->
                ClassifiedError(
                    if (isVpnActive()) {
                        "socket_eperm: disable VPN and retry (and ensure Network/Internet permission is on)"
                    } else {
                        "socket_eperm: enable Network/Internet permission for this app, mobile data on, retry"
                    },
                    retryable = true,
                )
            else -> ClassifiedError(t.message ?: "http_error", retryable = true)
        }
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
                url.trimEnd('/') + "/" + transactionId.trimStart('/')
            }
        } catch (_: Exception) {
            url
        }
    }

    private fun smsManager(subscriptionId: Int): SmsManager {
        return if (subscriptionId >= 0) {
            @Suppress("DEPRECATION")
            SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
    }

    private suspend fun downloadViaSmsManager(contentLocation: String, pending: MmsPending): ByteArray? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
            put(Telephony.Mms.CONTENT_LOCATION, contentLocation)
            put(Telephony.Mms.TRANSACTION_ID, pending.transactionId)
            put(Telephony.Mms.READ, 0)
            put(Telephony.Mms.SEEN, 0)
            put(Telephony.Mms.DATE, pending.receivedAtEpochMs / 1000L)
            put(Telephony.Mms.MESSAGE_TYPE, 130)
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
                val pi = PendingIntent.getBroadcast(
                    context,
                    pending.id.toInt() and 0x7FFFFFFF,
                    Intent(action),
                    flags,
                )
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
            runCatching { resolver.delete(destUri, null, null) }
            return null
        }

        val bytes = readDownloadedPdu(destUri)
        if (bytes == null || bytes.isEmpty()) {
            Log.w(TAG, "SmsManager download ok but empty body at $destUri")
            return null
        }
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
        val id = messageUri.lastPathSegment ?: return null
        val partUri = Uri.parse("content://mms/part")
        return try {
            context.contentResolver.query(
                partUri,
                arrayOf(
                    Telephony.Mms.Part._ID,
                    Telephony.Mms.Part.CONTENT_TYPE,
                    Telephony.Mms.Part._DATA,
                    Telephony.Mms.Part.TEXT,
                ),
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
                if (chunks.isEmpty()) {
                    null
                } else {
                    chunks.firstOrNull { it.size > 32 && (it[0].toInt() and 0xFF) == 0x8C }
                        ?: chunks.maxByOrNull { it.size }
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

    /**
     * HTTP GET on the held MMS network. Keeps process bound for the full
     * connect+read so proxy sockets stay on the MMS APN.
     *
     * AT&T (and many carriers): content-location is a private MMSC IP that is
     * only reachable via the APN MMS proxy (e.g. proxy.mobile.att.net:80).
     * Direct TCP to 166.137.x times out from the UE data address.
     */
    private fun httpGet(
        network: Network,
        contentLocation: String,
        apn: MmsApnInfo?,
    ): ByteArray {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val previous = if (Build.VERSION.SDK_INT >= 23) {
            cm.boundNetworkForProcess
        } else {
            null
        }

        val bound = try {
            cm.bindProcessToNetwork(network)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "bindProcessToNetwork failed; using Network.openConnection only", t)
            false
        }

        try {
            val url = URL(contentLocation)
            val resolvedApn = apn ?: guessAttApnIfNeeded(contentLocation)
            val proxyHost = resolvedApn?.proxyHost?.takeIf { it.isNotBlank() }
            val proxyPort = resolvedApn?.proxyPort?.takeIf { it > 0 } ?: 80

            Log.i(
                TAG,
                "HTTP GET apn=${resolvedApn?.apnName} proxyHost=$proxyHost proxyPort=$proxyPort " +
                    "mmsc=${resolvedApn?.mmsc}",
            )

            // Proxy FIRST when present — direct to MMSC IP usually black-holes on AT&T.
            val attempts = buildList {
                if (proxyHost != null) {
                    val addr = resolveProxyAddress(network, proxyHost, proxyPort)
                    add("proxy:$proxyHost:$proxyPort" to Proxy(Proxy.Type.HTTP, addr))
                }
                add("direct" to null as Proxy?)
            }

            var lastError: Throwable? = null
            for ((label, proxy) in attempts) {
                try {
                    val timeout = if (proxy == null && proxyHost != null) {
                        DIRECT_FALLBACK_TIMEOUT_MS // fail over quickly if proxy was preferred
                    } else {
                        CONNECT_TIMEOUT_MS
                    }
                    Log.i(TAG, "HTTP GET attempt=$label url=${contentLocation.take(100)}")
                    val conn = openConn(network, url, proxy, bound, timeout)
                    applyMmsHeaders(conn, resolvedApn)
                    conn.connect()
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        val err = conn.errorStream?.readBytes()?.decodeToString()?.take(200)
                        conn.disconnect()
                        throw IllegalStateException("http_$code:${err.orEmpty()}")
                    }
                    val bytes = conn.inputStream.use { it.readBytes() }
                    conn.disconnect()
                    Log.i(TAG, "HTTP GET ok attempt=$label bytes=${bytes.size}")
                    return bytes
                } catch (t: Throwable) {
                    Log.w(TAG, "HTTP GET attempt=$label failed", t)
                    lastError = t
                }
            }
            throw lastError ?: IllegalStateException("http_error")
        } finally {
            if (bound) {
                try {
                    cm.bindProcessToNetwork(previous)
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Resolve proxy hostname on the MMS network so we don't use Wi‑Fi DNS
     * for a host that only exists on the carrier network.
     */
    private fun resolveProxyAddress(network: Network, host: String, port: Int): InetSocketAddress {
        return try {
            val addrs = network.getAllByName(host)
            if (addrs.isNotEmpty()) {
                Log.i(TAG, "Resolved proxy $host → ${addrs[0].hostAddress} on MMS network")
                InetSocketAddress(addrs[0], port)
            } else {
                InetSocketAddress(host, port)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Proxy DNS on MMS network failed for $host; using unresolved", t)
            InetSocketAddress.createUnresolved(host, port)
        }
    }

    /**
     * Device APN table shows AT&T-style proxy; content-location hosts in 166.137/16
     * are AT&T MMSC. If resolver missed the row, still try the known proxy.
     */
    private fun guessAttApnIfNeeded(contentLocation: String): MmsApnInfo? {
        val host = runCatching { URL(contentLocation).host }.getOrNull() ?: return null
        if (!host.startsWith("166.137.") && !host.contains("att.net", ignoreCase = true)) {
            return null
        }
        Log.i(TAG, "Using AT&T MMS proxy fallback for host=$host")
        return MmsApnInfo(
            mmsc = "http://mmsc.mobile.att.net/",
            proxyHost = "proxy.mobile.att.net",
            proxyPort = 80,
            user = null,
            password = null,
            apnName = "att-fallback",
        )
    }

    private fun openConn(
        network: Network,
        url: URL,
        proxy: Proxy?,
        processBound: Boolean,
        connectTimeoutMs: Int,
    ): HttpURLConnection {
        return when {
            proxy != null && processBound ->
                url.openConnection(proxy) as HttpURLConnection
            proxy != null -> {
                // Bound process preferred; without it proxy may use wrong interface.
                try {
                    url.openConnection(proxy) as HttpURLConnection
                } catch (_: Exception) {
                    network.openConnection(url) as HttpURLConnection
                }
            }
            else ->
                network.openConnection(url) as HttpURLConnection
        }.also { conn ->
            conn.instanceFollowRedirects = false
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "GET"
        }
    }

    private fun applyMmsHeaders(conn: HttpURLConnection, apn: MmsApnInfo?) {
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
        private const val DIRECT_FALLBACK_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 90_000
        private const val DOWNLOAD_TIMEOUT_MS = 120_000L
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val USER_AGENT = "Android-Mms/2.0"
        private const val UA_PROF =
            "http://www.google.com/oha/rdf/ua-profile-kila.xml"

        /** Shown when INTERNET is a denied runtime permission (GrapheneOS Network, etc.). */
        const val INTERNET_PERMISSION_DENIED =
            "internet_permission_denied: enable Network/Internet for srw-sms in system Settings → Apps"
    }
}
