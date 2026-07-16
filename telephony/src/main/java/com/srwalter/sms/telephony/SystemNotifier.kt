package com.srwalter.sms.telephony

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import com.srwalter.sms.domain.NotificationPolicyEngine
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.PendingNotificationRepository
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Single-thread notification dispatcher with per-folder policy (PR11).
 */
class SystemNotifier(
    private val context: Context,
    private val policyEngine: NotificationPolicyEngine,
    private val pendingRepo: PendingNotificationRepository,
    private val coordinator: PendingNotificationCoordinator?,
    private val launchIntentFactory: (threadId: Long) -> Intent,
) : Notifier {

    private val notifyDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "srw-sms-notify").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + notifyDispatcher)

    init {
        ensureChannels()
    }

    override fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder) {
        scope.launch {
            try {
                val decision = policyEngine.decide(
                    folder = folder,
                    threadId = thread.id,
                    mutedUntilEpochMillis = thread.notificationMutedUntilEpochMillis,
                    snoozedUntilEpochMillis = thread.snoozedUntilEpochMillis,
                    nowWallClockMillis = System.currentTimeMillis(),
                )

                if (decision.showAlert || decision.updateSummary) {
                    // Allowed or summary — proceed with immediate notification.
                    postLocked(thread, message, folder)
                } else {
                    // Rate-limited / suppressed — enqueue for later and schedule alarm.
                    Log.d(TAG, "rate-limited/suppressed (${decision.reason}), enqueuing thread=${thread.id}")
                    pendingRepo.enqueue(thread.id, folder.name)
                    coordinator?.scheduleAlarm()
                }
            } catch (t: Throwable) {
                Log.e(TAG, "notify failed", t)
            }
        }
    }

    override fun cancelThread(threadId: Long) {
        scope.launch {
            NotificationManagerCompat.from(context).cancel(notifIdForThread(threadId))
            NotificationManagerCompat.from(context).cancel(SUMMARY_ID)
        }
    }

    private suspend fun postLocked(thread: ThreadSummary, message: Message, folder: Folder) {
        val decision = policyEngine.decide(
            folder = folder,
            threadId = thread.id,
            mutedUntilEpochMillis = thread.notificationMutedUntilEpochMillis,
            snoozedUntilEpochMillis = thread.snoozedUntilEpochMillis,
            nowWallClockMillis = System.currentTimeMillis(),
        )
        if (!decision.showAlert && !decision.updateSummary) {
            Log.d(TAG, "suppressed reason=${decision.reason}")
            return
        }

        val config = policyEngine.configFor(folder)
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) {
            Log.d(TAG, "notifications disabled")
            return
        }

        val open = launchIntentFactory(thread.id)
        val pi = PendingIntent.getActivity(
            context,
            thread.id.toInt(),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = thread.displayName.ifBlank { thread.normalizedAddressKey }
        val body = message.body.take(200)

        if (decision.showAlert) {
            val person = Person.Builder().setName(title).setImportant(true).build()
            val builder = NotificationCompat.Builder(context, config.channelId)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(
                    when (config.importance) {
                        com.srwalter.sms.domain.NotificationImportance.HIGH ->
                            NotificationCompat.PRIORITY_HIGH
                        com.srwalter.sms.domain.NotificationImportance.LOW ->
                            NotificationCompat.PRIORITY_LOW
                        com.srwalter.sms.domain.NotificationImportance.NONE ->
                            NotificationCompat.PRIORITY_MIN
                        else -> NotificationCompat.PRIORITY_DEFAULT
                    },
                )
                .setNumber(thread.unreadCount.coerceAtLeast(1))

            if (config.useConversationStyle) {
                builder.setStyle(
                    NotificationCompat.MessagingStyle(person)
                        .addMessage(body, message.timestamp, person),
                )
            }

            // Quick-action buttons: Mark as Read + Reply
            builder.addAction(buildMarkReadAction(thread.id))
            builder.addAction(buildReplyAction(context, thread.id))

            nm.notify(notifIdForThread(thread.id), builder.build())
        } else if (decision.updateSummary) {
            val summary = NotificationCompat.Builder(context, CHANNEL_SUMMARY)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("New messages")
                .setContentText("Inbox has new messages")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setGroup(GROUP_INBOX)
                .setGroupSummary(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            nm.notify(SUMMARY_ID, summary)
        }
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        fun ch(id: String, name: String, importance: Int) {
            nm.createNotificationChannel(
                NotificationChannel(id, name, importance).apply {
                    description = name
                },
            )
        }
ch(CHANNEL_CONTACTS, "Contacts", NotificationManager.IMPORTANCE_HIGH)
        ch(CHANNEL_INBOX, "Inbox", NotificationManager.IMPORTANCE_DEFAULT)
        // Channel exists even when folder notifications are disabled in prefs
        ch(CHANNEL_SPAM, "Spam", NotificationManager.IMPORTANCE_LOW)
        ch(CHANNEL_SUMMARY, "Inbox summary", NotificationManager.IMPORTANCE_LOW)
    }

    /** Build the "Mark as Read" action button. */
    private fun buildMarkReadAction(threadId: Long): NotificationCompat.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = ACTION_MARK_READ
            putExtra(EXTRA_THREAD_ID, threadId)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            (threadId * 31 + 1).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_save,
            "Mark read",
            pi,
        ).build()
    }

    /** Build the "Reply" action with RemoteInput for inline text entry. */
    private fun buildReplyAction(ctx: Context, threadId: Long): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(EXTRA_REPLY_TEXT).run {
            setLabel("Reply")
            build()
        }
        val intent = Intent(ctx, NotificationActionReceiver::class.java).apply {
            action = ACTION_REPLY
            putExtra(EXTRA_THREAD_ID, threadId)
        }
        val pi = PendingIntent.getBroadcast(
            ctx,
            (threadId * 31 + 2).toInt(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Reply",
            pi,
        ).addRemoteInput(remoteInput).setAllowGeneratedReplies(true).build()
    }

    companion object {
        private const val TAG = "SystemNotifier"
        const val CHANNEL_CONTACTS = "messages_contacts"
        const val CHANNEL_INBOX = "messages_inbox"
        const val CHANNEL_SPAM = "messages_spam"
        const val CHANNEL_SUMMARY = "messages_summary"
        const val GROUP_INBOX = "srw_sms_inbox"
        const val SUMMARY_ID = 1001
        const val EXTRA_THREAD_ID = "thread_id"
        const val ACTION_OPEN_THREAD = "com.srwalter.sms.OPEN_THREAD"
        const val ACTION_MARK_READ = "com.srwalter.sms.MARK_READ"
        const val ACTION_REPLY = "com.srwalter.sms.REPLY"
        const val EXTRA_REPLY_TEXT = "reply_text"

        /** Derive a stable notification ID from thread id. */
        fun notifIdForThread(threadId: Long): Int = (threadId % Int.MAX_VALUE).toInt()
    }
}
