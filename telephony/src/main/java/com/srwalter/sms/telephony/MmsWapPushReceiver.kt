package com.srwalter.sms.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.util.Log
import com.srwalter.sms.domain.IngestMmsNotificationUseCase
import com.srwalter.sms.domain.SubscriptionExtras
import com.srwalter.sms.telephony.mms.MmsDownloadWorker
import com.srwalter.sms.telephony.mms.MmsNotificationParser
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Default-SMS exclusive MMS WAP push receiver (PR12).
 * Parses NotificationInd best-effort, applies URL policy, persists mms_pending.
 * Download is scheduled only when mms_enabled (PR13).
 */
@AndroidEntryPoint
class MmsWapPushReceiver : BroadcastReceiver() {

    @Inject
    lateinit var ingestMmsNotificationUseCase: IngestMmsNotificationUseCase

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val data = intent.getByteArrayExtra("data")
                    ?: intent.getByteArrayExtra("pdu")
                val parsed = MmsNotificationParser.parse(data)
                if (parsed == null) {
                    Log.w(TAG, "WAP_PUSH could not extract content-location")
                    return@launch
                }
                val subId = extractSubId(intent)
                val result = ingestMmsNotificationUseCase.ingest(parsed, subId)
                Log.i(
                    TAG,
                    "MMS notif accepted=${result.accepted} reason=${result.reason} " +
                        "id=${result.pendingId} schedule=${result.scheduleDownload} " +
                        "url=${parsed.contentLocation.take(80)}",
                )
                if (result.scheduleDownload) {
                    result.pendingId?.let { id ->
                        MmsDownloadWorker.enqueue(appContext, id, force = false)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "MMS WAP_PUSH ingest failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun extractSubId(intent: Intent): Int {
        val extras = mutableMapOf<String, Int>()
        if (intent.hasExtra("subscription")) {
            extras["subscription"] = intent.getIntExtra("subscription", SubscriptionExtras.INVALID)
        }
        if (intent.hasExtra("android.telephony.extra.SUBSCRIPTION_INDEX")) {
            extras["android.telephony.extra.SUBSCRIPTION_INDEX"] =
                intent.getIntExtra(
                    "android.telephony.extra.SUBSCRIPTION_INDEX",
                    SubscriptionExtras.INVALID,
                )
        }
        val def = try {
            SubscriptionManager.getDefaultSmsSubscriptionId()
        } catch (_: Exception) {
            SubscriptionExtras.INVALID
        }
        return SubscriptionExtras.extractSubscriptionId(extras, def)
    }

    companion object {
        private const val TAG = "MmsWapPushReceiver"
    }
}
