package com.srwalter.sms.telephony

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.util.Log
import com.srwalter.sms.common.PhoneNormalize
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * RESPOND_VIA_MESSAGE — real SMS send for quick-reply (PR6).
 */
@AndroidEntryPoint
class HeadlessSmsSendService : Service() {

    @Inject
    lateinit var smsSender: SmsSender

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val uri: Uri? = intent.data
        val rawAddress = uri?.schemeSpecificPart?.substringBefore('?')?.removePrefix("//").orEmpty()
        val address = PhoneNormalize.normalizeOutbound(rawAddress)
        val body = intent.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: ""
        if (address == null || body.isBlank()) {
            Log.w(TAG, "missing/invalid address or body raw=$rawAddress")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        scope.launch {
            try {
                val result = smsSender.sendText(address, body, subscriptionId = -1, messageId = startId.toLong())
                Log.i(TAG, "quick-reply result=$result to=$address")
            } catch (t: Throwable) {
                Log.e(TAG, "quick-reply failed", t)
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val TAG = "HeadlessSmsSend"
    }
}
