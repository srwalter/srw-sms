package com.srwalter.sms.telephony

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import com.srwalter.sms.domain.FolderNotificationConfig
import com.srwalter.sms.domain.NotificationImportance
import com.srwalter.sms.domain.NotificationPolicyEngine
import com.srwalter.sms.domain.PreviewMode
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.PendingNotification
import com.srwalter.sms.domain.ports.PendingNotificationRepository
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Coordinates the pending-notification queue with rate-limit policy decisions.
 *
 * On alarm wake-up (or cold start), loads all pending entries from Room, runs each through
 * [NotificationPolicyEngine.decide], posts allowed notifications directly, and deletes
 * processed rows. If any remain, re-schedules an alarm.
 *
 * Posts notifications itself (not via [com.srwalter.sms.domain.ports.Notifier]) to avoid a
 * circular dependency: SystemNotifier → Coordinator → Notifier.
 */
class PendingNotificationCoordinator(
    private val context: Context,
    private val repository: PendingNotificationRepository,
    private val messageRepository: MessageRepository,
    private val policyEngine: NotificationPolicyEngine,
    private val launchIntentFactory: (threadId: Long) -> Intent,
) {

    /**
     * Process all pending notification entries.
     * @return true if there are still unprocessed entries (caller should re-schedule alarm).
     */
    suspend fun processPending(): Boolean = withContext(Dispatchers.IO) {
        val pending = repository.getAll()
        if (pending.isEmpty()) return@withContext false

        Log.d(TAG, "processing ${pending.size} pending notification(s)")

        // Resolve threads in bulk.
        val threadIds = pending.mapNotNull { it.threadId.takeIf { id -> id > 0 } }.distinct()
        val threadsById = buildMap(threadIds.size) {
            for (tid in threadIds) {
                messageRepository.getThread(tid)?.let { put(it.id, it) }
            }
        }

        val fired = mutableListOf<PendingNotification>()
        val wallNow = System.currentTimeMillis()

        for (pn in pending) {
            val folder = Folder.valueOf(pn.folderName)
            val config = policyEngine.configFor(folder)
            val thread = threadsById[pn.threadId]

            // Skip if we can't resolve the thread — it may have been deleted/archived.
            if (thread == null) {
                Log.w(TAG, "pending entry ${pn.id}: thread ${pn.threadId} not found, discarding")
                fired += pn // discard
                continue
            }

            // Re-check mute / enabled / snooze state at fire time.
            val decision = policyEngine.decide(
                folder = folder,
                threadId = thread.id,
                mutedUntilEpochMillis = thread.notificationMutedUntilEpochMillis,
                snoozedUntilEpochMillis = thread.snoozedUntilEpochMillis,
                nowWallClockMillis = wallNow,
            )

            when {
                decision.showAlert -> {
                    postAlertNotification(thread, folder, config)
                    fired += pn
                }
                decision.updateSummary -> {
                    postSummaryNotification(folder, config)
                    fired += pn
                }
                else -> {
                    // Still suppressed (muted, disabled, or rate-limited). Keep in queue.
                    Log.d(TAG, "pending entry ${pn.id}: still suppressed (${decision.reason})")
                }
            }
        }

        // Delete fired entries atomically.
        if (fired.isNotEmpty()) {
            repository.deleteByIds(fired.map { it.id })
            Log.d(TAG, "fired ${fired.size}, deleted from queue")
        }

        // Return true if there are remaining entries that need another alarm cycle.
        pending.size - fired.size > 0
    }

    /** Schedule an inexact alarm to re-check the pending queue in ~1 minute. */
    fun scheduleAlarm() {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, PendingNotificationReceiver::class.java).apply {
            action = ACTION_PROCESS_PENDING
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent, flags)

        val triggerAt = android.os.SystemClock.elapsedRealtime() + SCHEDULE_DELAY_MS
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            if (am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME, triggerAt, pi)
            }
        } else {
            // Pre-S: use setWindow for battery-friendly inexact alarm.
            am.setWindow(
                AlarmManager.ELAPSED_REALTIME,
                triggerAt,
                SCHEDULE_WINDOW_MS,
                pi,
            )
        }
        Log.d(TAG, "alarm scheduled in ~${SCHEDULE_DELAY_MS}ms")
    }

    /** Cancel any pending alarm (e.g., after all entries are processed). */
    fun cancelAlarm() {
        val intent = Intent(context, PendingNotificationReceiver::class.java).apply {
            action = ACTION_PROCESS_PENDING
        }
        val flags = PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent, flags)
        if (pi != null) {
            (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi)
            pi.cancel()
            Log.d(TAG, "alarm cancelled")
        }
    }

    private suspend fun postAlertNotification(thread: ThreadSummary, folder: Folder, config: FolderNotificationConfig) {
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return

        val message = latestInboundMessage(thread) ?: return
        val title = thread.displayName.ifBlank { thread.normalizedAddressKey }
        var body = message.body.take(200)
        if (config.showPreview == PreviewMode.HIDE) {
            body = context.getString(android.R.string.unknownName) // "New message" on most devices
        }

        val openIntent = launchIntentFactory(thread.id)
        val pi = PendingIntent.getActivity(
            context,
            thread.id.toInt(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val person = Person.Builder().setName(title).setImportant(true).build()
        val builder = NotificationCompat.Builder(context, config.channelId)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(importanceToAndroid(config.importance))
            .setNumber(thread.unreadCount.coerceAtLeast(1))

        if (config.useConversationStyle) {
            builder.setStyle(
                NotificationCompat.MessagingStyle(person)
                    .addMessage(body, message.timestamp, person),
            )
        }

        nm.notify(SystemNotifier.notifIdForThread(thread.id), builder.build())
    }

    private fun postSummaryNotification(folder: Folder, config: FolderNotificationConfig) {
        val nm = NotificationManagerCompat.from(context)
        val summary = NotificationCompat.Builder(context, SystemNotifier.CHANNEL_SUMMARY)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("New messages")
            .setContentText("${folder.name} has new messages")
            .setAutoCancel(true)
            .setGroup(SystemNotifier.GROUP_INBOX)
            .setGroupSummary(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        nm.notify(SystemNotifier.SUMMARY_ID, summary)
    }

    private suspend fun latestInboundMessage(thread: ThreadSummary): com.srwalter.sms.model.Message? {
        return messageRepository.listMessagesForThread(thread.id)
            .filter { it.direction == Direction.IN && !it.isReaction }
            .maxByOrNull { it.timestamp }
    }

    private fun importanceToAndroid(importance: NotificationImportance): Int = when (importance) {
        NotificationImportance.HIGH -> NotificationCompat.PRIORITY_HIGH
        NotificationImportance.LOW -> NotificationCompat.PRIORITY_LOW
        NotificationImportance.NONE -> NotificationCompat.PRIORITY_MIN
        else -> NotificationCompat.PRIORITY_DEFAULT
    }

    companion object {
        private const val TAG = "PendingNotifCoord"
        internal const val ACTION_PROCESS_PENDING = "com.srwalter.sms.PROCESS_PENDING_NOTIFICATIONS"
        private const val ALARM_REQUEST_CODE = 9001
        /** ~1 minute; not exact — the system may batch or defer. */
        private const val SCHEDULE_DELAY_MS: Long = 60_000L
        /** Window of flexibility around the trigger time for pre-S setWindow(). */
        private const val SCHEDULE_WINDOW_MS: Long = 30_000L
    }
}
