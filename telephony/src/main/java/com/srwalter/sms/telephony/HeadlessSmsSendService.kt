package com.srwalter.sms.telephony

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * RESPOND_VIA_MESSAGE headless service for default SMS eligibility.
 * PR4: stub that stops immediately. PR6 implements real SMS send.
 */
class HeadlessSmsSendService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "RESPOND_VIA_MESSAGE stub (send lands in PR6)")
        stopSelf(startId)
        return START_NOT_STICKY
    }

    companion object {
        private const val TAG = "HeadlessSmsSend"
    }
}
