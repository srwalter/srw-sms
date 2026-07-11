package com.srwalter.sms.data

import com.srwalter.sms.data.db.NotificationFolderPrefsEntity
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.FolderNotificationConfig
import com.srwalter.sms.domain.NotificationImportance
import com.srwalter.sms.domain.NotificationPolicyEngine
import com.srwalter.sms.domain.RateScope
import com.srwalter.sms.domain.ports.NotificationPrefsRepository
import com.srwalter.sms.model.Folder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class NotificationPrefsRepositoryImpl(
    private val db: SrwSmsDatabase,
) : NotificationPrefsRepository {

    private val dao = db.notificationFolderPrefsDao()
    private val seedMutex = Mutex()
    private var seeded = false

    private suspend fun ensureSeeded() {
        if (seeded) return
        seedMutex.withLock {
            if (seeded) return
            if (dao.getAll().isEmpty()) {
                NotificationPolicyEngine.defaultConfigs().values.forEach { cfg ->
                    dao.upsert(cfg.toEntity())
                }
            }
            seeded = true
        }
    }

    override fun observeConfigs(): Flow<Map<Folder, FolderNotificationConfig>> =
        dao.observeAll()
            .onStart { ensureSeeded() }
            .map { rows -> rows.toConfigMap() }

    override suspend fun getConfigs(): Map<Folder, FolderNotificationConfig> {
        ensureSeeded()
        return dao.getAll().toConfigMap()
    }

    override suspend fun saveFolder(config: FolderNotificationConfig) {
        ensureSeeded()
        dao.upsert(config.toEntity())
    }

    private fun List<NotificationFolderPrefsEntity>.toConfigMap(): Map<Folder, FolderNotificationConfig> {
        val fromDb = associate { entity ->
            val folder = Folder.valueOf(entity.folder)
            folder to entity.toConfig()
        }
        // Fill any missing folders from defaults
        return NotificationPolicyEngine.defaultConfigs().mapValues { (folder, def) ->
            fromDb[folder] ?: def
        }
    }

    private fun NotificationFolderPrefsEntity.toConfig(): FolderNotificationConfig {
        val f = Folder.valueOf(folder)
        return FolderNotificationConfig(
            folder = f,
            enabled = enabled,
            minIntervalMs = min_interval_ms,
            rateLimitScope = runCatching { RateScope.valueOf(rate_limit_scope) }
                .getOrDefault(RateScope.GLOBAL_FOLDER),
            summaryOnSuppress = summary_on_suppress,
            channelId = NotificationPolicyEngine.channelIdFor(f),
            importance = runCatching { NotificationImportance.valueOf(importance) }
                .getOrDefault(NotificationImportance.DEFAULT),
            useConversationStyle = use_conversation_style,
        )
    }

    private fun FolderNotificationConfig.toEntity(): NotificationFolderPrefsEntity =
        NotificationFolderPrefsEntity(
            folder = folder.name,
            enabled = enabled,
            min_interval_ms = minIntervalMs,
            rate_limit_scope = rateLimitScope.name,
            summary_on_suppress = summaryOnSuppress,
            importance = importance.name,
            use_conversation_style = useConversationStyle,
        )
}
