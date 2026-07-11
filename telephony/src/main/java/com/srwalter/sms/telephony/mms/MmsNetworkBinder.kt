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

    suspend fun requestMmsNetwork(timeoutMs: Long = 20_000L): Network? {
        requestWith(buildMmsRequest())?.let { return it }
        Log.i(TAG, "MMS capability request failed/timeout; trying cellular INTERNET")
        return requestWith(buildCellularInternetRequest(), timeoutMs)
    }

    private fun buildMmsRequest(): NetworkRequest {
        val b = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                b.addCapability(NetworkCapabilities.NET_CAPABILITY_MMS)
            } catch (_: Exception) {
                // capability constant always present from L; keep try for OEM quirks
            }
        }
        return b.build()
    }

    private fun buildCellularInternetRequest(): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

    private suspend fun requestWith(request: NetworkRequest, timeoutMs: Long = 20_000L): Network? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val finished = AtomicBoolean(false)
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (finished.compareAndSet(false, true)) {
                            try {
                                cm.unregisterNetworkCallback(this)
                            } catch (_: Exception) {
                            }
                            cont.resume(network)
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
