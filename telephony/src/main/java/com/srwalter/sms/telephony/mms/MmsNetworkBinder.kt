package com.srwalter.sms.telephony.mms

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Held MMS/cellular network for the duration of a retrieve.
 *
 * **Must** keep the [ConnectivityManager.NetworkCallback] registered until [close];
 * unregistering early tears down the MMS APN and causes
 * `socket failed: EPERM (Operation not permitted)` on subsequent opens.
 */
class MmsNetworkLease internal constructor(
    val network: Network,
    private val onRelease: () -> Unit,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            onRelease()
        }
    }
}

/**
 * Request a network suitable for MMS (cellular MMS capability, then cellular INTERNET).
 */
class MmsNetworkBinder(
    private val context: Context,
) {
    private val cm: ConnectivityManager =
        context.getSystemService(ConnectivityManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Acquire an MMS-capable (or cellular) network and **hold** it until the lease is closed.
     */
    suspend fun acquireMmsNetwork(timeoutMs: Long = 20_000L): MmsNetworkLease? {
        requestHeld(buildMmsRequest(), timeoutMs)?.let {
            Log.i(TAG, "Acquired MMS capability network")
            return it
        }
        Log.i(TAG, "MMS capability request failed/timeout; trying cellular INTERNET")
        requestHeld(buildCellularInternetRequest(), timeoutMs)?.let {
            Log.i(TAG, "Acquired cellular INTERNET network")
            return it
        }
        // Last resort: already-up network (no hold — weaker; openConnection may still work for default SMS)
        findExisting(NetworkCapabilities.NET_CAPABILITY_MMS)?.let {
            Log.i(TAG, "Using existing MMS network without hold")
            return MmsNetworkLease(it) {}
        }
        findExisting(NetworkCapabilities.NET_CAPABILITY_INTERNET, cellularOnly = true)?.let {
            Log.i(TAG, "Using existing cellular INTERNET without hold")
            return MmsNetworkLease(it) {}
        }
        return null
    }

    /** @deprecated Prefer [acquireMmsNetwork] so the request stays registered. */
    suspend fun requestMmsNetwork(timeoutMs: Long = 20_000L): Network? =
        acquireMmsNetwork(timeoutMs)?.also {
            // Caller that only wants Network and drops the lease immediately is wrong;
            // keep legacy API but do not auto-close here.
        }?.network

    private fun findExisting(
        capability: Int,
        cellularOnly: Boolean = true,
    ): Network? {
        return try {
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@firstOrNull false
                if (!caps.hasCapability(capability)) return@firstOrNull false
                if (cellularOnly && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    return@firstOrNull false
                }
                true
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildMmsRequest(): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_MMS)
            .build()

    private fun buildCellularInternetRequest(): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

    private suspend fun requestHeld(request: NetworkRequest, timeoutMs: Long): MmsNetworkLease? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val finished = AtomicBoolean(false)
                lateinit var callback: ConnectivityManager.NetworkCallback
                callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (!finished.compareAndSet(false, true)) return
                        // Keep callback registered until lease.close()
                        cont.resume(
                            MmsNetworkLease(network) {
                                try {
                                    cm.unregisterNetworkCallback(callback)
                                    Log.i(TAG, "Released MMS network lease")
                                } catch (t: Throwable) {
                                    Log.w(TAG, "unregisterNetworkCallback failed", t)
                                }
                            },
                        )
                    }

                    override fun onUnavailable() {
                        if (finished.compareAndSet(false, true)) {
                            try {
                                cm.unregisterNetworkCallback(this)
                            } catch (_: Exception) {
                            }
                            cont.resume(null)
                        }
                    }

                    override fun onLost(network: Network) {
                        Log.w(TAG, "MMS network lost while held")
                    }
                }
                cont.invokeOnCancellation {
                    try {
                        cm.unregisterNetworkCallback(callback)
                    } catch (_: Exception) {
                    }
                }
                try {
                    // Handler ensures callbacks on a looper thread (required on some OEMs).
                    cm.requestNetwork(request, callback, mainHandler)
                } catch (t: Throwable) {
                    Log.w(TAG, "requestNetwork failed", t)
                    if (finished.compareAndSet(false, true)) {
                        cont.resume(null)
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "MmsNetworkBinder"
    }
}
