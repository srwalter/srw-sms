package com.srwalter.sms.telephony

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import android.util.Log
import com.srwalter.sms.common.PhoneNormalize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed class SendResult {
    data class Queued(val parts: Int) : SendResult()
    data class Failed(val reason: String) : SendResult()
}

class SmsSender(
    private val context: Context,
) {
    fun segmentCount(body: String, subscriptionId: Int): Int {
        val sm = smsManager(subscriptionId)
        return sm.divideMessage(body).size.coerceAtLeast(1)
    }

    suspend fun sendText(
        address: String,
        body: String,
        subscriptionId: Int,
        messageId: Long,
    ): SendResult = withContext(Dispatchers.IO) {
        val dest = PhoneNormalize.normalizeOutbound(address)
            ?: return@withContext SendResult.Failed("invalid_recipient:$address")
        try {
            val sm = smsManager(subscriptionId)
            val parts = sm.divideMessage(body)
            val sentIntents = ArrayList<PendingIntent>()
            val deliveredIntents = ArrayList<PendingIntent>()
            for (i in parts.indices) {
                sentIntents.add(
                    PendingIntent.getBroadcast(
                        context,
                        (messageId * 10 + i).toInt(),
                        Intent(ACTION_SMS_SENT).putExtra(EXTRA_MESSAGE_ID, messageId),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
                deliveredIntents.add(
                    PendingIntent.getBroadcast(
                        context,
                        (messageId * 10 + 1000 + i).toInt(),
                        Intent(ACTION_SMS_DELIVERED).putExtra(EXTRA_MESSAGE_ID, messageId),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            }
            if (parts.size == 1) {
                sm.sendTextMessage(dest, null, body, sentIntents[0], deliveredIntents[0])
            } else {
                sm.sendMultipartTextMessage(dest, null, parts, sentIntents, deliveredIntents)
            }
            SendResult.Queued(parts.size)
        } catch (t: Throwable) {
            Log.e(TAG, "send failed to=$dest", t)
            SendResult.Failed(t.message ?: "send failed")
        }
    }

    private fun smsManager(subscriptionId: Int): SmsManager {
        return if (subscriptionId >= 0) {
            context.getSystemService(SmsManager::class.java)
                ?.createForSubscriptionId(subscriptionId)
                ?: SmsManager.getDefault()
        } else {
            SmsManager.getDefault()
        }
    }

    companion object {
        private const val TAG = "SmsSender"
        const val ACTION_SMS_SENT = "com.srwalter.sms.SMS_SENT"
        const val ACTION_SMS_DELIVERED = "com.srwalter.sms.SMS_DELIVERED"
        const val EXTRA_MESSAGE_ID = "message_id"
    }
}
