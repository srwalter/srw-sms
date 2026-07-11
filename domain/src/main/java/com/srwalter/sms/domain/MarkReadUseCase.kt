package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.model.Direction

/**
 * Dual-write read/unread for threads (Room + Telephony provider when ids exist).
 */
class MarkReadUseCase(
    private val messageRepository: MessageRepository,
    private val telephonySmsWriter: TelephonySmsWriter,
    private val notifier: Notifier,
) {
    suspend fun markThreadRead(threadId: Long) {
        val messages = messageRepository.listMessagesForThread(threadId)
        messageRepository.markRead(threadId, read = true)
        for (m in messages) {
            if (m.direction == Direction.IN) {
                m.providerSmsId?.let { telephonySmsWriter.markRead(it, read = true) }
            }
        }
        notifier.cancelThread(threadId)
    }

    /**
     * Mark conversation unread: latest inbound becomes unread (badge ≥ 1).
     * Dual-writes READ=0 on the provider row when available.
     */
    suspend fun markThreadUnread(threadId: Long) {
        val messages = messageRepository.listMessagesForThread(threadId)
        val latestInbound = messages
            .filter { it.direction == Direction.IN }
            .maxByOrNull { it.timestamp }
        messageRepository.markRead(threadId, read = false)
        latestInbound?.providerSmsId?.let { telephonySmsWriter.markRead(it, read = false) }
    }
}
