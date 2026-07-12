package com.srwalter.sms.telephony

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.srwalter.sms.common.PhoneNormalize

/**
 * Best-effort MSISDNs for this device (to exclude "self" from group thread keys).
 */
object SelfPhoneNumbers {

    fun collect(context: Context): Set<String> {
        val raw = LinkedHashSet<String>()
        try {
            val tm = context.getSystemService(TelephonyManager::class.java)
            tm?.line1Number?.takeIf { it.isNotBlank() }?.let { raw += it }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
                == PackageManager.PERMISSION_GRANTED
            ) {
                val sm = context.getSystemService(SubscriptionManager::class.java)
                val subs = if (Build.VERSION.SDK_INT >= 30) {
                    sm?.activeSubscriptionInfoList
                } else {
                    @Suppress("DEPRECATION")
                    sm?.activeSubscriptionInfoList
                }
                subs?.forEach { info ->
                    info.number?.takeIf { it.isNotBlank() }?.let { raw += it }
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        return raw.map { PhoneNormalize.normalize(it) }.filter { it.isNotEmpty() }.toSet()
    }
}
