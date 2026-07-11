package com.srwalter.sms.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Default-SMS exclusive inbound SMS receiver.
 * PR4: safe no-op stub (does not crash). PR5 wires IngestSmsUseCase.
 */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != android.provider.Telephony.Sms.Intents.SMS_DELIVER_ACTION) {
            return
        }
        Log.i(TAG, "SMS_DELIVER received (stub — ingest lands in PR5)")
    }

    companion object {
        private const val TAG = "SmsDeliverReceiver"
    }
}
