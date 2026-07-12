package com.srwalter.sms.telephony.mms

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.srwalter.sms.domain.ports.MmsApnInfo

/**
 * Lookup MMS APN (mmsc + proxy) for a subscription.
 *
 * Carrier MMSC content-location hosts (e.g. AT&T 166.137.x) are often only
 * reachable via the APN **MMS proxy** (e.g. proxy.mobile.att.net:80).
 */
class MmsApnResolver(
    private val context: Context,
) {
    fun resolve(subscriptionId: Int): MmsApnInfo? {
        val candidates = linkedSetOf<Uri>()
        // 1) Preferred APN (what the radio is using)
        candidates += Uri.parse("content://telephony/carriers/preferapn")
        // 2) Subscription-scoped table
        if (subscriptionId >= 0) {
            candidates += Uri.withAppendedPath(Telephony.Carriers.CONTENT_URI, "subId/$subscriptionId")
            candidates += Uri.parse("content://telephony/carriers/subId/$subscriptionId/preferapn")
        }
        // 3) All carriers (filter in code)
        candidates += Telephony.Carriers.CONTENT_URI

        for (uri in candidates) {
            resolveFromUri(uri, preferCurrent = true)?.let {
                Log.i(TAG, "APN from $uri → $it")
                return it
            }
        }
        for (uri in candidates) {
            resolveFromUri(uri, preferCurrent = false)?.let {
                Log.i(TAG, "APN (non-current) from $uri → $it")
                return it
            }
        }
        Log.w(TAG, "No MMS APN found (subId=$subscriptionId)")
        return null
    }

    private fun resolveFromUri(uri: Uri, preferCurrent: Boolean): MmsApnInfo? {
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
                    Telephony.Carriers.CURRENT,
                    Telephony.Carriers.CARRIER_ENABLED,
                ),
                null,
                null,
                null,
            )?.use { c ->
                val rows = readRows(c)
                val mmsRows = rows.filter { it.isMmsType }
                val pool = when {
                    preferCurrent && mmsRows.any { it.current } -> mmsRows.filter { it.current }
                    mmsRows.isNotEmpty() -> mmsRows
                    preferCurrent && rows.any { it.current } -> rows.filter { it.current }
                    else -> rows
                }
                // Prefer rows that actually define a proxy or mmsc
                pool.firstOrNull { !it.proxy.isNullOrBlank() || !it.mmsc.isNullOrBlank() }
                    ?.toInfo()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "APN query failed for $uri", t)
            null
        }
    }

    private data class ApnRow(
        val type: String,
        val mmsc: String?,
        val proxy: String?,
        val port: Int?,
        val user: String?,
        val pass: String?,
        val apn: String?,
        val current: Boolean,
        val enabled: Boolean,
    ) {
        val isMmsType: Boolean
            get() {
                if (type.isBlank() || type == "*") return true
                return type.split(',', ' ').any { it.equals("mms", ignoreCase = true) }
            }

        fun toInfo() = MmsApnInfo(
            mmsc = mmsc,
            proxyHost = proxy,
            proxyPort = port,
            user = user,
            password = pass,
            apnName = apn,
        )
    }

    private fun readRows(c: Cursor): List<ApnRow> {
        val typeIdx = c.getColumnIndex(Telephony.Carriers.TYPE)
        val mmscIdx = c.getColumnIndex(Telephony.Carriers.MMSC)
        val proxyIdx = c.getColumnIndex(Telephony.Carriers.MMSPROXY)
        val portIdx = c.getColumnIndex(Telephony.Carriers.MMSPORT)
        val userIdx = c.getColumnIndex(Telephony.Carriers.USER)
        val passIdx = c.getColumnIndex(Telephony.Carriers.PASSWORD)
        val apnIdx = c.getColumnIndex(Telephony.Carriers.APN)
        val currentIdx = c.getColumnIndex(Telephony.Carriers.CURRENT)
        val enabledIdx = c.getColumnIndex(Telephony.Carriers.CARRIER_ENABLED)
        val out = ArrayList<ApnRow>()
        while (c.moveToNext()) {
            val enabled = enabledIdx < 0 || c.getInt(enabledIdx) != 0
            if (!enabled) continue
            val portStr = if (portIdx >= 0) c.getString(portIdx) else null
            out += ApnRow(
                type = if (typeIdx >= 0) c.getString(typeIdx).orEmpty() else "",
                mmsc = if (mmscIdx >= 0) c.getString(mmscIdx)?.takeIf { it.isNotBlank() } else null,
                proxy = if (proxyIdx >= 0) c.getString(proxyIdx)?.takeIf { it.isNotBlank() } else null,
                port = portStr?.toIntOrNull(),
                user = if (userIdx >= 0) c.getString(userIdx) else null,
                pass = if (passIdx >= 0) c.getString(passIdx) else null,
                apn = if (apnIdx >= 0) c.getString(apnIdx) else null,
                current = currentIdx >= 0 && c.getInt(currentIdx) == 1,
                enabled = enabledIdx < 0 || c.getInt(enabledIdx) != 0,
            )
        }
        return out
    }

    companion object {
        private const val TAG = "MmsApnResolver"
    }
}
