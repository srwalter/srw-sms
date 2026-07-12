package com.srwalter.sms.domain

import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsSendRequest
import com.srwalter.sms.domain.ports.MmsSendResult
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.domain.ports.TelephonyMmsWriter
import com.srwalter.sms.model.AttachmentDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMmsDraft

data class SendMmsOutcome(
    val message: Message?,
    val result: MmsSendResult,
)

/**
 * Outbound MMS: size check, Room outbox row, dual-write provider, transport send (PR15).
 */
class SendMmsUseCase(
    private val messageRepository: MessageRepository,
    private val telephonyMmsWriter: TelephonyMmsWriter,
    private val transport: MmsTransport,
    private val featureFlags: MmsFeatureFlags,
    private val contactRepository: ContactRepository? = null,
) {
    suspend fun send(
        recipients: List<String>,
        body: String,
        subject: String? = null,
        parts: List<AttachmentDraft> = emptyList(),
        subscriptionId: Int = -1,
        force: Boolean = false,
    ): SendMmsOutcome {
        val validation = PhoneNormalize.validateRecipients(recipients)
        if (validation.valid.isEmpty()) {
            val detail = when {
                validation.invalid.isNotEmpty() ->
                    "invalid_recipients:${validation.invalid.joinToString(",")}"
                else -> "no_recipients"
            }
            return SendMmsOutcome(null, MmsSendResult.Failed(detail, retryable = false))
        }
        if (validation.invalid.isNotEmpty()) {
            return SendMmsOutcome(
                null,
                MmsSendResult.Failed(
                    "invalid_recipients:${validation.invalid.joinToString(",")}",
                    retryable = false,
                ),
            )
        }
        val cleaned = validation.valid
        if (!featureFlags.isMmsEnabled() && !force && parts.isNotEmpty()) {
            return SendMmsOutcome(
                null,
                MmsSendResult.Failed("mms_feature_disabled", retryable = false),
            )
        }
        // Multi-recipient without attachments still needs MMS group path when flag on,
        // or fails clearly if MMS disabled.
        if (cleaned.size > 1 && !featureFlags.isMmsEnabled() && !force) {
            return SendMmsOutcome(
                null,
                MmsSendResult.Failed("mms_feature_disabled_for_group", retryable = false),
            )
        }

        val size = MmsSizeLimits.check(parts, body.toByteArray(Charsets.UTF_8).size)
        if (!size.ok) {
            return SendMmsOutcome(
                null,
                MmsSendResult.Failed(size.reason ?: "size_check_failed", retryable = false),
            )
        }

        val ts = System.currentTimeMillis()
        val primary = cleaned.first()
        val key = Idempotency.sha256Hex(
            listOf("mms-out", cleaned.sorted().joinToString(","), body, ts.toString(), parts.size.toString())
                .joinToString("|"),
        )

        val draft = OutboundMmsDraft(
            idempotencyKey = key,
            address = primary,
            recipients = cleaned,
            body = body,
            subject = subject,
            timestamp = ts,
            subscriptionId = subscriptionId,
            status = MessageStatus.SENDING,
            attachments = parts,
        )
        val message = messageRepository.upsertOutboundMms(draft)

        // Resolve contacts for each recipient so group threads use Contacts folder.
        val resolver = contactRepository
        if (resolver != null) {
            for (peer in cleaned) {
                val resolved = resolver.resolve(peer) ?: continue
                messageRepository.linkContact(
                    threadId = message.threadId,
                    address = peer,
                    contactId = resolved.contactId,
                    displayName = resolved.displayName,
                    photoUri = resolved.photoUri,
                )
            }
        }

        val provider = telephonyMmsWriter.insertOutbox(
            recipients = cleaned,
            subject = subject,
            body = body,
            timestampMs = ts,
            subscriptionId = subscriptionId,
            parts = parts,
        )
        if (provider.providerMmsId != null) {
            messageRepository.updateMessageStatus(
                message.id,
                MessageStatus.SENDING,
                providerMmsId = provider.providerMmsId,
            )
        }

        val sendResult = transport.send(
            MmsSendRequest(
                recipients = cleaned,
                subject = subject,
                body = body,
                parts = parts,
                subscriptionId = subscriptionId,
                messageId = message.id,
                providerMmsId = provider.providerMmsId,
            ),
        )

        when (sendResult) {
            is MmsSendResult.Ok -> {
                messageRepository.updateMessageStatus(
                    message.id,
                    MessageStatus.SENT,
                    providerMmsId = sendResult.providerMmsId ?: provider.providerMmsId,
                )
            }
            is MmsSendResult.WaitingForMobileData -> {
                messageRepository.updateMessageStatus(message.id, MessageStatus.FAILED)
            }
            is MmsSendResult.Failed -> {
                messageRepository.updateMessageStatus(message.id, MessageStatus.FAILED)
            }
        }

        val refreshed = messageRepository.getMessage(message.id) ?: message
        return SendMmsOutcome(refreshed, sendResult)
    }
}
