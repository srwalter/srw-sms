package com.srwalter.sms.telephony

import android.util.Log
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.ThreadSummary

/** PR5 placeholder; PR11 posts real notifications. */
class NoOpNotifier : Notifier {
    override fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder) {
        Log.i(TAG, "notify folder=$folder thread=${thread.id} msg=${message.id}")
    }

    override fun cancelThread(threadId: Long) {}

    companion object {
        private const val TAG = "NoOpNotifier"
    }
}
