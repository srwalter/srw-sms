package com.srwalter.sms.telephony.mms

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.srwalter.sms.domain.ports.MmsApnInfo

/**
 * Lookup MMS APN (mmsc + proxy) for a subscription.
 */
class MmsApnResolver(
    private val context: Context,
) {
    fun resolve(subscriptionId: Int): MmsApnInfo? {
        val candidates = listOfNotNull(
            if (subscriptionId >= 0) {
                Uri.withAppendedPath(Telephony.Carriers.CONTENT_URI, "subId/$subscriptionId")
            } else {
                null
            },
            Telephony.Carriers.CONTENT_URI,
        )
        for (uri in candidates) {
            resolveFromUri(uri)?.let { return it }
        }
        return null
    }

    private fun resolveFromUri(uri: Uri): MmsApnInfo? {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(
                    Telephony.Carriers.TYPE,
                    Telephony.Carriers.MMSC,
                    Telephony.Carriers.MMSPROXY,
                    Telephony.Carriers.MMSPORT,
                    Telephony.Carriers.USER,
                    Telephony.Carriers.PASSWORD,
                    Telephony.Carriers.APN,
                ),
                null,
                null,
                null,
            )?.use { c ->
                val typeIdx = c.getColumnIndex(Telephony.Carriers.TYPE)
                val mmscIdx = c.getColumnIndex(Telephony.Carriers.MMSC)
                val proxyIdx = c.getColumnIndex(Telephony.Carriers.MMSPROXY)
                val portIdx = c.getColumnIndex(Telephony.Carriers.MMSPORT)
                val userIdx = c.getColumnIndex(Telephony.Carriers.USER)
                val passIdx = c.getColumnIndex(Telephony.Carriers.PASSWORD)
                val apnIdx = c.getColumnIndex(Telephony.Carriers.APN)
                while (c.moveToNext()) {
                    val type = if (typeIdx >= 0) c.getString(typeIdx).orEmpty() else ""
                    if (!type.contains("mms", ignoreCase = true) && type.isNotBlank() && type != "*") {
                        continue
                    }
                    val mmsc = if (mmscIdx >= 0) c.getString(mmscIdx) else null
                    val proxy = if (proxyIdx >= 0) c.getString(proxyIdx)?.takeIf { it.isNotBlank() } else null
                    val portStr = if (portIdx >= 0) c.getString(portIdx) else null
                    val port = portStr?.toIntOrNull()
                    val user = if (userIdx >= 0) c.getString(userIdx) else null
                    val pass = if (passIdx >= 0) c.getString(passIdx) else null
                    val apn = if (apnIdx >= 0) c.getString(apnIdx) else null
                    if (!mmsc.isNullOrBlank() || proxy != null) {
                        return MmsApnInfo(
                            mmsc = mmsc,
                            proxyHost = proxy,
                            proxyPort = port,
                            user = user,
                            password = pass,
                            apnName = apn,
                        )
                    }
                }
                null
            }
        } catch (t: Throwable) {
            Log.w(TAG, "APN query failed for $uri", t)
            null
        }
    }

    companion object {
        private const val TAG = "MmsApnResolver"
    }
}
