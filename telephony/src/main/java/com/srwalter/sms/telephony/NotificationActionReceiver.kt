package com.srwalter.sms.telephony

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.MarkReadUseCase
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMessageDraft
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Handles notification quick-action broadcasts: Mark-as-Read and inline Reply.
 */
@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    @Inject lateinit var markReadUseCase: MarkReadUseCase
    @Inject lateinit var messageRepository: MessageRepository
    @Inject lateinit var smsSender: SmsSender

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        val pendingResult = goAsync()

        when (intent.action) {
            SystemNotifier.ACTION_MARK_READ -> handleMarkRead(context, intent, pendingResult)
            SystemNotifier.ACTION_REPLY -> handleReply(context, intent, pendingResult)
            else -> pendingResult.finish()
        }
    }

    private fun handleMarkRead(
        context: Context,
        intent: Intent,
        pendingResult: android.content.BroadcastReceiver.PendingResult,
    ) {
        val threadId = intent.getLongExtra(SystemNotifier.EXTRA_THREAD_ID, -1L)
        if (threadId <= 0L) {
            Log.w(TAG, "mark-read missing thread_id")
            pendingResult.finish()
            return
        }

        scope.launch {
            try {
                markReadUseCase.markThreadRead(threadId)
                Log.d(TAG, "marked thread $threadId as read from notification")
            } catch (t: Throwable) {
                Log.e(TAG, "mark-read failed for thread=$threadId", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun handleReply(
        context: Context,
        intent: Intent,
        pendingResult: android.content.BroadcastReceiver.PendingResult,
    ) {
        val bundle = RemoteInput.getResultsFromIntent(intent)
        val replyText = bundle?.getCharSequence(SystemNotifier.EXTRA_REPLY_TEXT)?.toString()?.trim()
            .orEmpty()

        val threadId = intent.getLongExtra(SystemNotifier.EXTRA_THREAD_ID, -1L)
        if (threadId <= 0L || replyText.isEmpty()) {
            // Dismiss the inline-reply UI even on empty/missing text
            cancelNotification(context, threadId)
            pendingResult.finish()
            return
        }

        scope.launch {
            try {
                sendReplyDirectly(threadId, replyText)
                markReadUseCase.markThreadRead(threadId)
                Log.d(TAG, "replied to thread $threadId from notification")
            } catch (t: Throwable) {
                Log.e(TAG, "reply failed for thread=$threadId", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    /**
     * Send an SMS reply without opening the app.
     * Uses the primary address from the thread's normalizedAddressKey.
     */
    private suspend fun sendReplyDirectly(threadId: Long, body: String) {
        val thread = messageRepository.getThread(threadId) ?: run {
            Log.w(TAG, "sendReply: thread $threadId not found")
            return
        }

        val address = thread.normalizedAddressKey.substringBefore('\u001F').trim()
        if (address.isBlank()) {
            Log.w(TAG, "sendReply: no address for thread $threadId")
            return
        }

        val ts = System.currentTimeMillis()

        // Upsert outbound message into Room
        val key = Idempotency.smsKey(
            subscriptionId = -1,
            originatingAddress = address,
            serviceCenter = null,
            timestampMillis = ts,
            body = body,
            pduBlobSha256OrEmpty = "",
            format = "out",
        )
        val draft = OutboundMessageDraft(
            idempotencyKey = key,
            address = address,
            body = body,
            timestamp = ts,
            subscriptionId = -1,
            status = MessageStatus.SENDING,
            providerThreadId = thread.providerThreadId,
        )
        val msg = messageRepository.upsertOutbound(draft)

        // Send via SmsManager (also queues sent/delivered broadcast intents)
        smsSender.sendText(address, body, -1, msg.id)
    }

    private fun cancelNotification(context: Context, threadId: Long) {
        if (threadId > 0L) {
            NotificationManagerCompat.from(context).cancel(notifIdForThread(threadId))
        }
    }

    companion object {
        private const val TAG = "NotifActionReceiver"
    }
}

private fun notifIdForThread(threadId: Long): Int = (threadId % Int.MAX_VALUE).toInt()
