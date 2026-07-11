package com.srwalter.sms.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.util.Log
import com.srwalter.sms.domain.IngestSmsUseCase
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ParsedInboundSms
import com.srwalter.sms.domain.SubscriptionExtras
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Default-SMS exclusive inbound SMS receiver — runs failure-aware ingest.
 */
@AndroidEntryPoint
class SmsDeliverReceiver : BroadcastReceiver() {

    @Inject
    lateinit var ingestSmsUseCase: IngestSmsUseCase

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_DELIVER_ACTION) return
        val pending = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: emptyArray()
                if (messages.isEmpty()) return@launch
                val address = messages.first().displayOriginatingAddress.orEmpty()
                val body = messages.joinToString(separator = "") { it.displayMessageBody.orEmpty() }
                val timestamp = messages.first().timestampMillis
                val subId = extractSubId(intent)
                val pdus = intent.extras?.get("pdus") as? Array<*>
                val pduHash = if (pdus != null) {
                    val bytes = pdus.filterIsInstance<ByteArray>().fold(ByteArray(0)) { acc, b -> acc + b }
                    Idempotency.sha256Hex(bytes)
                } else {
                    ""
                }
                val result = ingestSmsUseCase.ingest(
                    ParsedInboundSms(
                        address = address,
                        body = body,
                        timestamp = timestamp,
                        subscriptionId = subId,
                        serviceCenter = messages.first().serviceCenterAddress,
                        pduSha256 = pduHash,
                    ),
                )
                Log.i(TAG, "ingested id=${result.message.id} folder=${result.folder} dup=${result.duplicate}")
            } catch (t: Throwable) {
                Log.e(TAG, "ingest failed", t)
            } finally {
                pending.finish()
            }
        }
    }

    private fun extractSubId(intent: Intent): Int {
        val extras = mutableMapOf<String, Int>()
        intent.extras?.keySet()?.forEach { key ->
            val v = intent.extras?.get(key)
            if (v is Int) extras[key] = v
        }
        // Explicit common keys
        if (intent.hasExtra("subscription")) {
            extras["subscription"] = intent.getIntExtra("subscription", SubscriptionExtras.INVALID)
        }
        if (intent.hasExtra("android.telephony.extra.SUBSCRIPTION_INDEX")) {
            extras["android.telephony.extra.SUBSCRIPTION_INDEX"] =
                intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", SubscriptionExtras.INVALID)
        }
        val def = try {
            SubscriptionManager.getDefaultSmsSubscriptionId()
        } catch (_: Exception) {
            SubscriptionExtras.INVALID
        }
        return SubscriptionExtras.extractSubscriptionId(extras, def)
    }

    companion object {
        private const val TAG = "SmsDeliverReceiver"
    }
}
