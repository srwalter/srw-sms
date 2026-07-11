package com.srwalter.sms.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Default-SMS exclusive MMS WAP push receiver.
 * Stub while mms_enabled=false (PR12+ implements download).
 */
class MmsWapPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != android.provider.Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) {
            return
        }
        Log.i(TAG, "WAP_PUSH_DELIVER received (MMS stub — disabled until PR12)")
    }

    companion object {
        private const val TAG = "MmsWapPushReceiver"
    }
}
