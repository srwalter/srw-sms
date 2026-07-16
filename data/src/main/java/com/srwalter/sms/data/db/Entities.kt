package com.srwalter.sms.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "threads",
    indices = [
        Index(value = ["provider_thread_id"], unique = false),
        Index(value = ["normalized_address_key"], unique = true),
        Index(value = ["folder"]),
    ],
)
data class ThreadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val provider_thread_id: Long? = null,
    val normalized_address_key: String,
    val participant_count: Int = 1,
    val is_group: Boolean = false,
    val snippet: String = "",
    val last_message_timestamp: Long = 0,
    val last_inbound_timestamp: Long = 0,
    val folder: String = "INBOX",
    val folder_override: String? = null,
    val unread_count: Int = 0,
    val notification_muted_until_epoch_millis: Long? = null,
    /** User-set snooze expiry; notifications deferred until this wall-clock time. */
    val notification_snoozed_until_epoch_millis: Long? = null,
    /** Auto-derived title (participants / address). */
    val display_name: String = "",
    /**
     * User-chosen group title. When non-null/non-blank, shown instead of [display_name]
     * and not overwritten by contact refresh.
     */
    val custom_title: String? = null,
    val photo_uri: String? = null,
)

@Entity(
    tableName = "thread_participants",
    primaryKeys = ["thread_id", "address"],
    foreignKeys = [
        ForeignKey(
            entity = ThreadEntity::class,
            parentColumns = ["id"],
            childColumns = ["thread_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("thread_id")],
)
data class ThreadParticipantEntity(
    val thread_id: Long,
    val address: String,
    val contact_id: Long? = null,
    val display_name_cache: String? = null,
    val photo_uri_cache: String? = null,
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ThreadEntity::class,
            parentColumns = ["id"],
            childColumns = ["thread_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["idempotency_key"], unique = true),
        Index(value = ["provider_sms_id"], unique = true),
        Index(value = ["provider_mms_id"], unique = true),
        Index("thread_id"),
        Index("timestamp"),
    ],
)
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val thread_id: Long,
    val provider_sms_id: Long? = null,
    val provider_mms_id: Long? = null,
    val idempotency_key: String,
    val type: String = "SMS",
    val direction: String,
    val sender_address: String,
    val body: String,
    val subject: String? = null,
    val timestamp: Long,
    val subscription_id: Int = -1,
    val status: String = "RECEIVED",
    val read: Boolean = false,
    val seen: Boolean = false,
    val spam_matched_rule_id: Long? = null,
    val is_spam: Boolean = false,
    val needs_provider_sync: Boolean = false,
    /** Reaction glyph when this row is a reaction message (not shown as its own bubble). */
    val reaction_emoji: String? = null,
    val reaction_to_message_id: Long? = null,
)

@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["message_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("message_id")],
)
data class AttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val message_id: Long,
    val part_index: Int,
    val content_type: String,
    val file_name: String,
    val local_path: String,
    val size_bytes: Long,
    val provider_part_id: Long? = null,
)

@Entity(tableName = "spam_rules")
data class SpamRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val pattern: String,
    val target: String,
    val enabled: Boolean = true,
    val order_index: Int = 0,
    val case_insensitive: Boolean = true,
    val created_at: Long = 0,
)

@Entity(
    tableName = "self_write_log",
    indices = [Index("provider_id"), Index("created_elapsed")],
)
data class SelfWriteLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val provider_uri: String,
    val provider_id: Long,
    val op: String,
    val created_elapsed: Long,
)

@Entity(tableName = "pending_provider_delete")
data class PendingProviderDeleteEntity(
    @PrimaryKey val provider_id: Long,
    val room_message_id: Long? = null,
    val enqueued_at: Long,
    val attempts: Int = 0,
)

@Entity(tableName = "pending_reconcile")
data class PendingReconcileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val provider_sms_id: Long?,
    val idempotency_key: String?,
    val payload_json: String?,
    val kind: String,
    val enqueued_at: Long,
    val attempts: Int = 0,
)

@Entity(tableName = "notification_rate_state")
data class NotificationRateStateEntity(
    @PrimaryKey val rate_key: String,
    val last_alert_elapsed_ms: Long,
)

@Entity(tableName = "notification_folder_prefs")
data class NotificationFolderPrefsEntity(
    @PrimaryKey val folder: String,
    val enabled: Boolean,
    val min_interval_ms: Long,
    val rate_limit_scope: String,
    val summary_on_suppress: Boolean,
    val importance: String,
    val use_conversation_style: Boolean,
)

@Entity(
    tableName = "mms_pending",
    indices = [
        Index(value = ["transaction_id"], unique = true),
        Index(value = ["content_location"], unique = false),
        Index(value = ["status"]),
    ],
)
data class MmsPendingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transaction_id: String,
    val content_location: String,
    val from_address: String? = null,
    val subject: String? = null,
    val expiry_epoch_ms: Long? = null,
    val size_bytes: Long? = null,
    val subscription_id: Int = -1,
    val status: String = "PENDING",
    val status_detail: String? = null,
    val received_at_epoch_ms: Long,
    val raw_pdu_sha256: String? = null,
    val local_path: String? = null,
    val attempt_count: Int = 0,
    val message_id: Long? = null,
)

/**
 * One entry per inbound message whose notification was deferred by rate limiting.
 * Persisted so we survive process death between enqueue and alarm fire.
 */
@Entity(
    tableName = "pending_notifications",
    indices = [Index("enqueued_at_elapsed_ms")],
)
data class PendingNotificationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val thread_id: Long,
    val folder_name: String,
    /** Monotonic elapsed millis at time of enqueue. */
    val enqueued_at_elapsed_ms: Long,
)

@Entity(tableName = "app_meta")
data class AppMetaEntity(
    @PrimaryKey val key: String,
    val value: String,
)
