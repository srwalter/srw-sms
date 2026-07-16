package com.srwalter.sms.data

import com.srwalter.sms.data.db.AttachmentEntity
import com.srwalter.sms.data.db.MessageEntity
import com.srwalter.sms.data.db.SpamRuleEntity
import com.srwalter.sms.data.db.ThreadEntity
import com.srwalter.sms.data.db.ThreadParticipantEntity
import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.MessageType
import com.srwalter.sms.model.Participant
import com.srwalter.sms.model.SpamRule
import com.srwalter.sms.model.ThreadSummary

fun ThreadEntity.toModel(): ThreadSummary = ThreadSummary(
    id = id,
    providerThreadId = provider_thread_id,
    normalizedAddressKey = normalized_address_key,
    participantCount = participant_count,
    isGroup = is_group,
    snippet = snippet,
    lastMessageTimestamp = last_message_timestamp,
    lastInboundTimestamp = last_inbound_timestamp,
    folder = Folder.valueOf(folder),
    folderOverride = folder_override?.let { Folder.valueOf(it) },
    unreadCount = unread_count,
    notificationMutedUntilEpochMillis = notification_muted_until_epoch_millis,
    snoozedUntilEpochMillis = notification_snoozed_until_epoch_millis,
    displayName = custom_title?.takeIf { it.isNotBlank() } ?: display_name,
    hasCustomTitle = !custom_title.isNullOrBlank(),
    photoUri = photo_uri,
)

fun MessageEntity.toModel(): Message = Message(
    id = id,
    threadId = thread_id,
    providerSmsId = provider_sms_id,
    providerMmsId = provider_mms_id,
    idempotencyKey = idempotency_key,
    type = MessageType.valueOf(type),
    direction = Direction.valueOf(direction),
    senderAddress = sender_address,
    body = body,
    subject = subject,
    timestamp = timestamp,
    subscriptionId = subscription_id,
    status = MessageStatus.valueOf(status),
    read = read,
    seen = seen,
    spamMatchedRuleId = spam_matched_rule_id,
    isSpam = is_spam,
    needsProviderSync = needs_provider_sync,
    reactionEmoji = reaction_emoji,
    reactionToMessageId = reaction_to_message_id,
)

fun ThreadParticipantEntity.toModel(): Participant = Participant(
    address = address,
    contactId = contact_id,
    displayName = display_name_cache,
)

fun AttachmentEntity.toModel(): Attachment = Attachment(
    id = id,
    messageId = message_id,
    partIndex = part_index,
    contentType = content_type,
    fileName = file_name,
    localPath = local_path,
    sizeBytes = size_bytes,
    providerPartId = provider_part_id,
)

fun SpamRuleEntity.toModel(): SpamRule = SpamRule(
    id = id,
    name = name,
    pattern = pattern,
    target = MatchTarget.valueOf(target),
    enabled = enabled,
    orderIndex = order_index,
    caseInsensitive = case_insensitive,
    createdAt = created_at,
)

fun SpamRule.toEntity(): SpamRuleEntity = SpamRuleEntity(
    id = id,
    name = name,
    pattern = pattern,
    target = target.name,
    enabled = enabled,
    order_index = orderIndex,
    case_insensitive = caseInsensitive,
    created_at = createdAt,
)
