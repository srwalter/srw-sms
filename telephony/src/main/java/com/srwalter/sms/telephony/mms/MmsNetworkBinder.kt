package com.srwalter.sms.telephony.mms

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Request a network suitable for MMS (cellular MMS capability, then cellular INTERNET).
 */
class MmsNetworkBinder(
    private val context: Context,
) {
    private val cm: ConnectivityManager =
        context.getSystemService(ConnectivityManager::class.java)

    suspend fun requestMmsNetwork(timeoutMs: Long = 15_000L): Network? {
        // Prefer already-available MMS network (no long wait).
        findExisting(NetworkCapabilities.NET_CAPABILITY_MMS)?.let {
            Log.i(TAG, "Using existing MMS network")
            return it
        }
        requestWith(buildMmsRequest(), timeoutMs = timeoutMs)?.let {
            Log.i(TAG, "Got MMS capability network")
            return it
        }
        Log.i(TAG, "MMS capability request failed/timeout; trying cellular INTERNET")
        findExisting(NetworkCapabilities.NET_CAPABILITY_INTERNET, cellularOnly = true)?.let {
            Log.i(TAG, "Using existing cellular INTERNET")
            return it
        }
        return requestWith(buildCellularInternetRequest(), timeoutMs)
    }

    private fun findExisting(
        capability: Int,
        cellularOnly: Boolean = true,
    ): Network? {
        return try {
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

    private fun buildMmsRequest(): NetworkRequest {
        val b = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_MMS)
        return b.build()
    }

    private fun buildCellularInternetRequest(): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

    private suspend fun requestWith(request: NetworkRequest, timeoutMs: Long = 15_000L): Network? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val finished = AtomicBoolean(false)
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (finished.compareAndSet(false, true)) {
                            // Leave registered briefly — Network handle remains usable for openConnection.
                            // Unregister after a short hold so the radio is not permanently requested.
                            try {
                                cont.resume(network)
                            } finally {
                                // Unregister on a delay would be ideal; immediate unregister is OK
                                // because we bindProcessToNetwork / use Network.openConnection.
                                try {
                                    cm.unregisterNetworkCallback(this)
                                } catch (_: Exception) {
                                }
                            }
                        }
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
                }
                cont.invokeOnCancellation {
                    try {
                        cm.unregisterNetworkCallback(callback)
                    } catch (_: Exception) {
                    }
                }
                try {
                    cm.requestNetwork(request, callback)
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
