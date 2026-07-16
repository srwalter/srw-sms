package com.srwalter.sms.domain

import com.srwalter.sms.common.ElapsedClock
import com.srwalter.sms.common.SystemElapsedClock
import com.srwalter.sms.domain.ports.RateLimitStore
import com.srwalter.sms.model.Folder
import java.util.concurrent.atomic.AtomicReference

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
 * Configs are mutable so settings UI can update live without recreating the engine.
 */
class NotificationPolicyEngine(
    private val rateLimitStore: RateLimitStore,
    private val clock: ElapsedClock = SystemElapsedClock,
    initialConfigs: Map<Folder, FolderNotificationConfig> = defaultConfigs(),
) {
    private val configs = AtomicReference(initialConfigs)

    fun configFor(folder: Folder): FolderNotificationConfig =
        configs.get()[folder] ?: defaultConfigs().getValue(folder)

    fun allConfigs(): Map<Folder, FolderNotificationConfig> = configs.get()

    fun replaceConfigs(map: Map<Folder, FolderNotificationConfig>) {
        configs.set(map.toMap())
    }

    fun updateFolder(config: FolderNotificationConfig) {
        configs.updateAndGet { current ->
            current + (config.folder to config)
        }
    }

    suspend fun decide(
        folder: Folder,
        threadId: Long,
        mutedUntilEpochMillis: Long?,
        snoozedUntilEpochMillis: Long?,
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
        // Snooze defers like rate-limiting — goes into pending queue for alarm re-check.
        if (snoozedUntilEpochMillis != null && nowWallClockMillis < snoozedUntilEpochMillis) {
            return NotificationDecision(
                showAlert = false,
                updateSummary = config.summaryOnSuppress,
                reason = "snoozed",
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
        const val FIFTEEN_MIN_MS: Long = 15L * 60L * 1000L
        const val ONE_HOUR_MS: Long = 60L * 60L * 1000L
        const val SIX_HOURS_MS: Long = 6L * 60L * 60L * 1000L
        const val TWELVE_HOURS_MS: Long = 12L * 60L * 60L * 1000L
        const val ONE_DAY_MS: Long = 24L * 60L * 60L * 1000L

        /** Per-conversation snooze duration presets (label → ms). */
        val SNOOZE_PRESETS: List<Pair<String, Long>> = listOf(
            "15 minutes" to FIFTEEN_MIN_MS,
            "1 hour" to ONE_HOUR_MS,
            "6 hours" to SIX_HOURS_MS,
            "24 hours" to ONE_DAY_MS,
        )

        /** User-facing interval presets (label → ms). 0 = every message. */
        val INTERVAL_PRESETS: List<Pair<String, Long>> = listOf(
            "Every message" to 0L,
            "15 minutes" to FIFTEEN_MIN_MS,
            "1 hour" to ONE_HOUR_MS,
            "6 hours" to SIX_HOURS_MS,
            "12 hours" to TWELVE_HOURS_MS,
            "24 hours" to ONE_DAY_MS,
        )

        fun channelIdFor(folder: Folder): String = when (folder) {
            Folder.CONTACTS -> "messages_contacts"
            Folder.INBOX -> "messages_inbox"
            Folder.SPAM -> "messages_spam"
            Folder.ARCHIVE -> "messages_archive"
        }

        fun defaultConfigs(): Map<Folder, FolderNotificationConfig> = mapOf(
            Folder.CONTACTS to FolderNotificationConfig(
                folder = Folder.CONTACTS,
                enabled = true,
                minIntervalMs = 0L,
                rateLimitScope = RateScope.PER_THREAD,
                summaryOnSuppress = false,
                channelId = channelIdFor(Folder.CONTACTS),
                importance = NotificationImportance.HIGH,
                useConversationStyle = true,
            ),
            Folder.INBOX to FolderNotificationConfig(
                folder = Folder.INBOX,
                enabled = true,
                minIntervalMs = SIX_HOURS_MS,
                rateLimitScope = RateScope.GLOBAL_FOLDER,
                summaryOnSuppress = true,
                channelId = channelIdFor(Folder.INBOX),
                importance = NotificationImportance.DEFAULT,
                useConversationStyle = false,
            ),
            Folder.SPAM to FolderNotificationConfig(
                folder = Folder.SPAM,
                enabled = false,
                minIntervalMs = 0L,
                rateLimitScope = RateScope.GLOBAL_FOLDER,
                summaryOnSuppress = false,
                channelId = channelIdFor(Folder.SPAM),
                importance = NotificationImportance.NONE,
                useConversationStyle = false,
            ),
            Folder.ARCHIVE to FolderNotificationConfig(
                folder = Folder.ARCHIVE,
                enabled = false,
                minIntervalMs = 0L,
                rateLimitScope = RateScope.GLOBAL_FOLDER,
                summaryOnSuppress = false,
                channelId = channelIdFor(Folder.ARCHIVE),
                importance = NotificationImportance.NONE,
                useConversationStyle = false,
            ),
        )

        fun intervalLabel(ms: Long): String =
            INTERVAL_PRESETS.firstOrNull { it.second == ms }?.first
                ?: if (ms <= 0L) "Every message" else "${ms / 60_000L} minutes"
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
