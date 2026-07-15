package com.srwalter.sms.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Wakes on alarm to process pending (rate-limited) notifications.
 * Loads entries from Room → decides via policy engine → posts allowed ones → deletes processed rows.
 */
class PendingNotificationReceiver : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PROCESS_PENDING) {
            Log.w(TAG, "unexpected action: ${intent.action}")
            return
        }

        val pendingResult = goAsync()
        Log.d(TAG, "alarm fired, processing pending notifications")

        val coordinator = PendingNotificationCoordinatorHolder.coordinator
        if (coordinator == null) {
            Log.e(TAG, "coordinator not initialized yet (app may be starting), deferring")
            pendingResult.finish()
            return
        }

        scope.launch {
            try {
                val stillPending = coordinator.processPending()
                if (stillPending) {
                    coordinator.scheduleAlarm()
                } else {
                    coordinator.cancelAlarm()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "processPending failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "PendingNotifRx"
        internal const val ACTION_PROCESS_PENDING = "com.srwalter.sms.PROCESS_PENDING_NOTIFICATIONS"
    }
}

/**
 * Simple holder so SrwSmsApp can set the Hilt-injected coordinator once at startup.
 * BroadcastReceiver reads from here — no DI wiring needed in the receiver itself.
 */
object PendingNotificationCoordinatorHolder {
    @Volatile
    var coordinator: PendingNotificationCoordinator? = null
}
