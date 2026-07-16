package com.srwalter.sms.model

enum class MessageType {
    SMS,
    MMS,
}

enum class Direction {
    IN,
    OUT,
}

enum class MessageStatus {
    RECEIVED,
    SENDING,
    SENT,
    FAILED,
    DELIVERED,
}

enum class MatchTarget {
    SENDER,
    BODY,
    BOTH,
}

data class SpamRule(
    val id: Long = 0,
    val name: String,
    val pattern: String,
    val target: MatchTarget,
    val enabled: Boolean = true,
    val orderIndex: Int = 0,
    val caseInsensitive: Boolean = true,
    val createdAt: Long = 0,
)

data class SpamMatch(
    val ruleId: Long,
    val ruleName: String,
)

data class Participant(
    val address: String,
    val contactId: Long? = null,
    val displayName: String? = null,
)

data class Message(
    val id: Long = 0,
    val threadId: Long = 0,
    val providerSmsId: Long? = null,
    val providerMmsId: Long? = null,
    val idempotencyKey: String,
    val type: MessageType = MessageType.SMS,
    val direction: Direction,
    val senderAddress: String,
    val body: String,
    val subject: String? = null,
    val timestamp: Long,
    val subscriptionId: Int = -1,
    val status: MessageStatus = MessageStatus.RECEIVED,
    val read: Boolean = false,
    val seen: Boolean = false,
    val spamMatchedRuleId: Long? = null,
    val isSpam: Boolean = false,
    val needsProviderSync: Boolean = false,
    /** When set, this row is a reaction attached to [reactionToMessageId], not a normal bubble. */
    val reactionEmoji: String? = null,
    val reactionToMessageId: Long? = null,
    /** Contact name for the sender (from address book). Null/unset means fall back to [senderAddress]. */
    val senderDisplayName: String? = null,
) {
    val isReaction: Boolean get() = !reactionEmoji.isNullOrBlank()
}

data class ThreadSummary(
    val id: Long,
    val providerThreadId: Long? = null,
    val normalizedAddressKey: String,
    val participantCount: Int = 1,
    val isGroup: Boolean = false,
    val snippet: String = "",
    val lastMessageTimestamp: Long = 0,
    val lastInboundTimestamp: Long = 0,
    val folder: Folder = Folder.INBOX,
    val folderOverride: Folder? = null,
    val unreadCount: Int = 0,
    val notificationMutedUntilEpochMillis: Long? = null,
    /** User-set snooze expiry; notifications deferred until this wall-clock time. */
    val snoozedUntilEpochMillis: Long? = null,
    val displayName: String = "",
    /** True when [displayName] is a user-set group title (not auto roster). */
    val hasCustomTitle: Boolean = false,
    val photoUri: String? = null,
)

data class InboundMessageDraft(
    val idempotencyKey: String,
    val address: String,
    val senderAddress: String,
    val body: String,
    val timestamp: Long,
    val subscriptionId: Int,
    val providerSmsId: Long? = null,
    val providerThreadId: Long? = null,
    val isSpam: Boolean = false,
    val spamMatchedRuleId: Long? = null,
    val needsProviderSync: Boolean = false,
    val pduSha256: String? = null,
)

/** Draft for inbound MMS after RetrieveConf parse (PR14). */
data class InboundMmsDraft(
    val idempotencyKey: String,
    val address: String,
    val senderAddress: String,
    val body: String,
    val subject: String? = null,
    val timestamp: Long,
    val subscriptionId: Int,
    val providerMmsId: Long? = null,
    val providerThreadId: Long? = null,
    val isSpam: Boolean = false,
    val spamMatchedRuleId: Long? = null,
    val needsProviderSync: Boolean = false,
    val attachments: List<AttachmentDraft> = emptyList(),
    /**
     * All remote participants for threading (sender + other recipients, self excluded).
     * Size > 1 ⇒ group conversation key.
     */
    val recipients: List<String> = emptyList(),
)

data class AttachmentDraft(
    val partIndex: Int,
    val contentType: String,
    val fileName: String,
    val localPath: String,
    val sizeBytes: Long,
    val providerPartId: Long? = null,
)

data class OutboundMessageDraft(
    val idempotencyKey: String,
    val address: String,
    val body: String,
    val timestamp: Long,
    val subscriptionId: Int,
    val providerSmsId: Long? = null,
    val providerThreadId: Long? = null,
    val status: MessageStatus = MessageStatus.SENDING,
)

/** Outbound MMS (attachments and/or multi-recipient group). */
data class OutboundMmsDraft(
    val idempotencyKey: String,
    /** Primary address for thread key (first recipient) or combined key. */
    val address: String,
    val recipients: List<String>,
    val body: String,
    val subject: String? = null,
    val timestamp: Long,
    val subscriptionId: Int = -1,
    val providerMmsId: Long? = null,
    val providerThreadId: Long? = null,
    val status: MessageStatus = MessageStatus.SENDING,
    val attachments: List<AttachmentDraft> = emptyList(),
)
