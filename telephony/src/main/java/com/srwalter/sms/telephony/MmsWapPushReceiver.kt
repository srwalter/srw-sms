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
 * Default-SMS exclusive MMS WAP push receiver.
 * Parses NotificationInd, persists mms_pending, schedules download when enabled.
 */
@AndroidEntryPoint
class MmsWapPushReceiver : BroadcastReceiver() {

    @Inject
    lateinit var ingestMmsNotificationUseCase: IngestMmsNotificationUseCase

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION &&
            intent.action != Telephony.Sms.Intents.WAP_PUSH_RECEIVED_ACTION
        ) {
            Log.w(TAG, "Ignoring action=${intent.action}")
            return
        }
        val mime = intent.type ?: intent.getStringExtra("mimeType")
        Log.i(
            TAG,
            "WAP_PUSH action=${intent.action} type=$mime extras=${intent.extras?.keySet()?.joinToString()}",
        )

        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val data = extractPdu(intent)
                if (data == null || data.isEmpty()) {
                    Log.w(TAG, "WAP_PUSH empty PDU (keys=${intent.extras?.keySet()})")
                    return@launch
                }
                Log.i(TAG, "WAP_PUSH pduBytes=${data.size} head=${data.take(8).joinToString(" ") { "%02x".format(it) }}")

                val parsed = MmsNotificationParser.parse(data)
                if (parsed == null) {
                    Log.w(
                        TAG,
                        "WAP_PUSH could not extract content-location " +
                            "(bytes=${data.size}, asciiHint=${data.toString(Charsets.ISO_8859_1).take(200)})",
                    )
                    return@launch
                }
                val subId = extractSubId(intent)
                val result = ingestMmsNotificationUseCase.ingest(parsed, subId)
                Log.i(
                    TAG,
                    "MMS notif accepted=${result.accepted} reason=${result.reason} " +
                        "id=${result.pendingId} schedule=${result.scheduleDownload} " +
                        "url=${parsed.contentLocation.take(120)} from=${parsed.fromAddress}",
                )
                if (result.scheduleDownload) {
                    result.pendingId?.let { id ->
                        MmsDownloadWorker.enqueue(appContext, id, force = false)
                        Log.i(TAG, "Enqueued MmsDownloadWorker for pending=$id")
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "MMS WAP_PUSH ingest failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun extractPdu(intent: Intent): ByteArray? {
        // Framework typically puts the MMS NotificationInd in "data" after WSP decode.
        intent.getByteArrayExtra("data")?.takeIf { it.isNotEmpty() }?.let { return it }
        intent.getByteArrayExtra("pdu")?.takeIf { it.isNotEmpty() }?.let { return it }
        // Some OEMs
        intent.getByteArrayExtra(Telephony.Sms.Intents.WAP_PUSH_RECEIVED_ACTION)?.takeIf { it.isNotEmpty() }?.let { return it }
        val extras = intent.extras ?: return null
        for (key in extras.keySet()) {
            val v = extras.get(key)
            if (v is ByteArray && v.isNotEmpty() && v.size > 8) {
                Log.i(TAG, "Using byte[] extra key=$key size=${v.size}")
                return v
            }
        }
        return null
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
        // PhoneConstants.SUBSCRIPTION_KEY used on some versions
        if (intent.hasExtra("subscription_id")) {
            extras["subscription"] = intent.getIntExtra("subscription_id", SubscriptionExtras.INVALID)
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
