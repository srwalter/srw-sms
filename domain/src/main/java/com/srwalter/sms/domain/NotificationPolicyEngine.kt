package com.srwalter.sms.domain

import com.srwalter.sms.common.ElapsedClock
import com.srwalter.sms.common.SystemElapsedClock
import com.srwalter.sms.model.Folder
import com.srwalter.sms.domain.ports.RateLimitStore

enum class RateScope {
    GLOBAL_FOLDER,
    PER_THREAD,
}

enum class NotificationImportance {
    NONE,
    LOW,
    DEFAULT,
    HIGH,
}

enum class PreviewMode {
    SHOW,
    HIDE,
}

data class FolderNotificationConfig(
    val folder: Folder,
    val enabled: Boolean,
    val minIntervalMs: Long,
    val rateLimitScope: RateScope = RateScope.GLOBAL_FOLDER,
    val summaryOnSuppress: Boolean = true,
    val channelId: String,
    val importance: NotificationImportance = NotificationImportance.DEFAULT,
    val vibration: Boolean = true,
    val useConversationStyle: Boolean = true,
    val showPreview: PreviewMode = PreviewMode.SHOW,
)

data class NotificationDecision(
    val showAlert: Boolean,
    val updateSummary: Boolean,
    val reason: String,
)

/**
 * Pure policy decision + rate-limit coordination (KD-8).
 * Actual Android notifications are posted by a Notifier adapter on a single-thread dispatcher.
 */
class NotificationPolicyEngine(
    private val rateLimitStore: RateLimitStore,
    private val clock: ElapsedClock = SystemElapsedClock,
    private val configs: Map<Folder, FolderNotificationConfig> = defaultConfigs(),
) {
    fun configFor(folder: Folder): FolderNotificationConfig =
        configs[folder] ?: defaultConfigs().getValue(folder)

    suspend fun decide(
        folder: Folder,
        threadId: Long,
        mutedUntilEpochMillis: Long?,
        nowWallClockMillis: Long,
    ): NotificationDecision {
        val config = configFor(folder)
        if (!config.enabled) {
            return NotificationDecision(
                showAlert = false,
                updateSummary = false,
                reason = "folder_disabled",
            )
        }
        if (mutedUntilEpochMillis != null && nowWallClockMillis < mutedUntilEpochMillis) {
            return NotificationDecision(
                showAlert = false,
                updateSummary = false,
                reason = "thread_muted",
            )
        }
        if (config.minIntervalMs <= 0L) {
            return NotificationDecision(
                showAlert = true,
                updateSummary = false,
                reason = "no_rate_limit",
            )
        }
        val key = rateKey(config, threadId)
        val nowElapsed = clock.elapsedMillis()
        val allowed = rateLimitStore.tryAcquire(key, config.minIntervalMs, nowElapsed)
        return if (allowed) {
            NotificationDecision(showAlert = true, updateSummary = false, reason = "alert")
        } else {
            NotificationDecision(
                showAlert = false,
                updateSummary = config.summaryOnSuppress,
                reason = "rate_limited",
            )
        }
    }

    private fun rateKey(config: FolderNotificationConfig, threadId: Long): String =
        when (config.rateLimitScope) {
            RateScope.GLOBAL_FOLDER -> "folder:${config.folder.name}"
            RateScope.PER_THREAD -> "thread:$threadId"
        }

    companion object {
        const val SIX_HOURS_MS: Long = 6L * 60L * 60L * 1000L

        /**
         * Interim defaults: **every new message notifies** (all folders, no rate limit).
         * Per-folder rate limits (e.g. Inbox 6h) and spam-off remain implemented in
         * [decide] / [plannedConfigs] for a later PR — not applied yet.
         */
        fun defaultConfigs(): Map<Folder, FolderNotificationConfig> = mapOf(
            Folder.CONTACTS to FolderNotificationConfig(
                folder = Folder.CONTACTS,
                enabled = true,
                minIntervalMs = 0L,
                rateLimitScope = RateScope.PER_THREAD,
                summaryOnSuppress = false,
                channelId = "messages_contacts",
                importance = NotificationImportance.HIGH,
                useConversationStyle = true,
            ),
            Folder.INBOX to FolderNotificationConfig(
                folder = Folder.INBOX,
                enabled = true,
                minIntervalMs = 0L, // was SIX_HOURS_MS — re-enable via plannedConfigs later
                rateLimitScope = RateScope.GLOBAL_FOLDER,
                summaryOnSuppress = true,
                channelId = "messages_inbox",
                importance = NotificationImportance.DEFAULT,
                useConversationStyle = true,
            ),
            Folder.SPAM to FolderNotificationConfig(
                folder = Folder.SPAM,
                enabled = true, // was false — still notify for now
                minIntervalMs = 0L,
                rateLimitScope = RateScope.GLOBAL_FOLDER,
                summaryOnSuppress = false,
                channelId = "messages_spam",
                importance = NotificationImportance.LOW,
                useConversationStyle = false,
            ),
        )

        /** Target production policy (not wired yet). */
        fun plannedConfigs(): Map<Folder, FolderNotificationConfig> = mapOf(
            Folder.CONTACTS to defaultConfigs().getValue(Folder.CONTACTS),
            Folder.INBOX to defaultConfigs().getValue(Folder.INBOX).copy(
                minIntervalMs = SIX_HOURS_MS,
                useConversationStyle = false,
            ),
            Folder.SPAM to defaultConfigs().getValue(Folder.SPAM).copy(
                enabled = false,
                importance = NotificationImportance.NONE,
            ),
        )
    }
}

/** In-memory rate store for tests and early wiring before Room. */
class InMemoryRateLimitStore : RateLimitStore {
    private val last = mutableMapOf<String, Long>()

    override suspend fun tryAcquire(key: String, minIntervalMs: Long, nowElapsedMs: Long): Boolean {
        synchronized(this) {
            val prev = last[key]
            if (prev != null && nowElapsedMs - prev < minIntervalMs) {
                return false
            }
            last[key] = nowElapsedMs
            return true
        }
    }

    override suspend fun lastAlertElapsed(key: String): Long? = synchronized(this) { last[key] }
}
