package com.srwalter.sms.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ThreadDao {
    @Query("SELECT * FROM threads WHERE folder = :folder ORDER BY last_message_timestamp DESC")
    fun observeByFolder(folder: String): Flow<List<ThreadEntity>>

    @Query("SELECT * FROM threads WHERE id = :id")
    suspend fun getById(id: Long): ThreadEntity?

    @Query("SELECT * FROM threads WHERE normalized_address_key = :key LIMIT 1")
    suspend fun getByAddressKey(key: String): ThreadEntity?

    @Query("SELECT * FROM threads WHERE provider_thread_id = :providerId LIMIT 1")
    suspend fun getByProviderThreadId(providerId: Long): ThreadEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(thread: ThreadEntity): Long

    @Update
    suspend fun update(thread: ThreadEntity)

    @Query("SELECT * FROM threads WHERE normalized_address_key IN (:keys)")
    suspend fun getByAddressKeys(keys: List<String>): List<ThreadEntity>

    @Query("SELECT * FROM threads")
    suspend fun getAll(): List<ThreadEntity>

    @Query("SELECT * FROM threads WHERE folder = :folder ORDER BY last_message_timestamp DESC")
    suspend fun getAllByFolder(folder: String): List<ThreadEntity>

    @Query("DELETE FROM threads WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface ParticipantDao {
    @Query("SELECT * FROM thread_participants WHERE thread_id = :threadId")
    suspend fun forThread(threadId: Long): List<ThreadParticipantEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(participant: ThreadParticipantEntity)

    @Query("DELETE FROM thread_participants WHERE thread_id = :threadId")
    suspend fun clearThread(threadId: Long)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE thread_id = :threadId ORDER BY timestamp ASC")
    fun observeForThread(threadId: Long): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE thread_id = :threadId ORDER BY timestamp ASC")
    suspend fun listForThread(threadId: Long): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE idempotency_key = :key LIMIT 1")
    suspend fun findByIdempotencyKey(key: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun getById(id: Long): MessageEntity?

    @Query("SELECT * FROM messages WHERE provider_sms_id = :providerId LIMIT 1")
    suspend fun findByProviderSmsId(providerId: Long): MessageEntity?

    @Query("SELECT * FROM messages WHERE provider_mms_id = :providerId LIMIT 1")
    suspend fun findByProviderMmsId(providerId: Long): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(message: MessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(messages: List<MessageEntity>): List<Long>

    @Query(
        "SELECT provider_sms_id FROM messages WHERE provider_sms_id IS NOT NULL AND provider_sms_id IN (:ids)",
    )
    suspend fun existingProviderSmsIds(ids: List<Long>): List<Long>

    @Query(
        "SELECT provider_mms_id FROM messages WHERE provider_mms_id IS NOT NULL AND provider_mms_id IN (:ids)",
    )
    suspend fun existingProviderMmsIds(ids: List<Long>): List<Long>

    @Query("SELECT idempotency_key FROM messages WHERE idempotency_key IN (:keys)")
    suspend fun existingIdempotencyKeys(keys: List<String>): List<String>

    @Update
    suspend fun update(message: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM messages WHERE thread_id = :threadId")
    suspend fun deleteForThread(threadId: Long)

    @Query("UPDATE messages SET read = :read WHERE thread_id = :threadId")
    suspend fun markThreadRead(threadId: Long, read: Boolean)

    @Query("UPDATE messages SET read = :read WHERE thread_id = :threadId AND direction = 'IN'")
    suspend fun markInboundRead(threadId: Long, read: Boolean)

    @Query(
        "SELECT * FROM messages WHERE thread_id = :threadId AND direction = 'IN' " +
            "ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun latestInbound(threadId: Long): MessageEntity?

    @Query(
        "UPDATE messages SET read = 0 WHERE id = :messageId",
    )
    suspend fun markMessageUnread(messageId: Long)

    @Query(
        "SELECT COUNT(*) FROM messages WHERE thread_id = :threadId AND direction = 'IN' AND read = 0",
    )
    suspend fun unreadInboundCount(threadId: Long): Int

    @Query("SELECT * FROM messages WHERE needs_provider_sync = 1")
    suspend fun needingProviderSync(): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE type = 'MMS' AND body IN " +
            "('(attachment)', '(image)', '(media)', '(MMS)') " +
            "ORDER BY timestamp DESC",
    )
    suspend fun listPlaceholderMms(): List<MessageEntity>

    /** Inbound MMS still on a 1:1 thread (likely missing group recipients). */
    @Query(
        "SELECT m.* FROM messages m INNER JOIN threads t ON t.id = m.thread_id " +
            "WHERE m.type = 'MMS' AND m.direction = 'IN' AND t.is_group = 0 " +
            "AND m.timestamp >= :sinceEpochMs ORDER BY m.timestamp DESC",
    )
    suspend fun listRecentOneToOneInboundMms(sinceEpochMs: Long): List<MessageEntity>

    @Query("UPDATE messages SET thread_id = :newThreadId WHERE thread_id = :oldThreadId")
    suspend fun reassignThread(oldThreadId: Long, newThreadId: Long)
}

@Dao
interface SpamRuleDao {
    @Query("SELECT * FROM spam_rules ORDER BY order_index ASC")
    fun observeAll(): Flow<List<SpamRuleEntity>>

    @Query("SELECT * FROM spam_rules WHERE enabled = 1 ORDER BY order_index ASC")
    suspend fun enabledOrdered(): List<SpamRuleEntity>

    @Query("SELECT * FROM spam_rules ORDER BY order_index ASC")
    suspend fun allOrdered(): List<SpamRuleEntity>

    /** Auto-generate id when 0 — do not use REPLACE (collapses multiple id=0 inserts). */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(rule: SpamRuleEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: SpamRuleEntity): Long

    @Query("DELETE FROM spam_rules WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE spam_rules SET order_index = :order WHERE id = :id")
    suspend fun setOrder(id: Long, order: Int)
}

@Dao
interface SelfWriteLogDao {
    @Insert
    suspend fun insert(row: SelfWriteLogEntity): Long

    @Query(
        "SELECT COUNT(*) FROM self_write_log WHERE provider_id = :providerId AND created_elapsed > :minElapsed",
    )
    suspend fun countRecent(providerId: Long, minElapsed: Long): Int

    @Query("DELETE FROM self_write_log WHERE created_elapsed < :beforeElapsed")
    suspend fun purgeOlderThan(beforeElapsed: Long)
}

@Dao
interface PendingDeleteDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: PendingProviderDeleteEntity)

    @Query("SELECT * FROM pending_provider_delete WHERE provider_id = :id")
    suspend fun get(id: Long): PendingProviderDeleteEntity?

    @Query("SELECT COUNT(*) FROM pending_provider_delete WHERE provider_id = :id")
    suspend fun contains(id: Long): Int

    @Query("DELETE FROM pending_provider_delete WHERE provider_id = :id")
    suspend fun remove(id: Long)

    @Query("SELECT * FROM pending_provider_delete")
    suspend fun all(): List<PendingProviderDeleteEntity>
}

@Dao
interface PendingReconcileDao {
    @Insert
    suspend fun insert(row: PendingReconcileEntity): Long

    @Query("SELECT * FROM pending_reconcile ORDER BY enqueued_at ASC")
    suspend fun all(): List<PendingReconcileEntity>

    @Query("DELETE FROM pending_reconcile WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface RateStateDao {
    @Query("SELECT * FROM notification_rate_state WHERE rate_key = :key")
    suspend fun get(key: String): NotificationRateStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: NotificationRateStateEntity)

    @Transaction
    suspend fun tryAcquire(key: String, minIntervalMs: Long, nowElapsedMs: Long): Boolean {
        val existing = get(key)
        if (existing != null && nowElapsedMs - existing.last_alert_elapsed_ms < minIntervalMs) {
            return false
        }
        upsert(NotificationRateStateEntity(key, nowElapsedMs))
        return true
    }
}

@Dao
interface MmsPendingDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(row: MmsPendingEntity): Long

    @Query("SELECT * FROM mms_pending WHERE transaction_id = :tx LIMIT 1")
    suspend fun findByTransactionId(tx: String): MmsPendingEntity?

    @Query("SELECT * FROM mms_pending WHERE content_location = :url LIMIT 1")
    suspend fun findByContentLocation(url: String): MmsPendingEntity?

    @Query("SELECT * FROM mms_pending ORDER BY received_at_epoch_ms DESC")
    fun observeAll(): Flow<List<MmsPendingEntity>>

    /** Hide rows that finished ingest (DOWNLOADED with a Room message link). */
    @Query(
        "SELECT * FROM mms_pending WHERE NOT (status = 'DOWNLOADED' AND message_id IS NOT NULL) " +
            "ORDER BY received_at_epoch_ms DESC",
    )
    fun observeIncomplete(): Flow<List<MmsPendingEntity>>

    @Query("SELECT COUNT(*) FROM mms_pending WHERE status IN ('PENDING','WAITING_FOR_MOBILE_DATA','DOWNLOADING','DISABLED')")
    fun observeActiveCount(): Flow<Int>

    @Query("SELECT * FROM mms_pending WHERE status = :status ORDER BY received_at_epoch_ms DESC")
    suspend fun listByStatus(status: String): List<MmsPendingEntity>

    @Query("UPDATE mms_pending SET status = :status, status_detail = :detail WHERE id = :id")
    suspend fun updateStatus(id: Long, status: String, detail: String?)

    @Query(
        "UPDATE mms_pending SET status = :status, status_detail = :detail, " +
            "local_path = :localPath, attempt_count = :attempts, message_id = :messageId WHERE id = :id",
    )
    suspend fun updateDownloadResult(
        id: Long,
        status: String,
        detail: String?,
        localPath: String?,
        attempts: Int,
        messageId: Long?,
    )

    @Query("SELECT * FROM mms_pending WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): MmsPendingEntity?

    @Query("UPDATE mms_pending SET attempt_count = attempt_count + 1 WHERE id = :id")
    suspend fun incrementAttempts(id: Long)

    @Query("DELETE FROM mms_pending WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface AttachmentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(row: AttachmentEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<AttachmentEntity>)

    @Query("SELECT * FROM attachments WHERE message_id = :messageId ORDER BY part_index ASC")
    suspend fun listForMessage(messageId: Long): List<AttachmentEntity>

    @Query(
        "SELECT a.* FROM attachments a " +
            "INNER JOIN messages m ON m.id = a.message_id " +
            "WHERE m.thread_id = :threadId ORDER BY a.message_id, a.part_index",
    )
    fun observeForThread(threadId: Long): Flow<List<AttachmentEntity>>

    @Query("DELETE FROM attachments WHERE message_id = :messageId")
    suspend fun deleteForMessage(messageId: Long)

    @Query("SELECT local_path FROM attachments")
    suspend fun allLocalPaths(): List<String>

    @Query("SELECT * FROM attachments WHERE message_id IN (:messageIds)")
    suspend fun listForMessages(messageIds: List<Long>): List<AttachmentEntity>
}

@Dao
interface NotificationFolderPrefsDao {
    @Query("SELECT * FROM notification_folder_prefs")
    fun observeAll(): Flow<List<NotificationFolderPrefsEntity>>

    @Query("SELECT * FROM notification_folder_prefs")
    suspend fun getAll(): List<NotificationFolderPrefsEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: NotificationFolderPrefsEntity)
}

@Dao
interface PendingNotificationDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(row: PendingNotificationEntity): Long

    @Query("SELECT * FROM pending_notifications ORDER BY enqueued_at_elapsed_ms ASC")
    suspend fun getAll(): List<PendingNotificationEntity>

    @Query("DELETE FROM pending_notifications WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)
}

@Dao
interface AppMetaDao {
    @Query("SELECT value FROM app_meta WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: AppMetaEntity)
}
