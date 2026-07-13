package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.model.Direction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Dual-write read/unread for threads (Room + Telephony provider when ids exist).
 *
 * Room is always updated synchronously. Provider writes are fire-and-forget so they never block
 * callers (e.g., broadcast receivers with strict timeouts). If a provider write fails or is slow,
 * Room remains durable and correctness is unaffected per "durability first" policy.
 */
class MarkReadUseCase(
    private val messageRepository: MessageRepository,
    private val telephonySmsWriter: TelephonySmsWriter,
    private val notifier: Notifier,
) {
    /** Detached scope for fire-and-forget provider writes — survives caller cancellation/timeouts. */
    private val providerWriteScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun markThreadRead(threadId: Long) {
        val messages = messageRepository.listMessagesForThread(threadId)
        messageRepository.markRead(threadId, read = true)
        notifier.cancelThread(threadId)
        launchProviderWrites(messages.filter { it.direction == Direction.IN }, threadId, read = true)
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
        latestInbound?.providerSmsId
            ?.let { launchSingleProviderWrite(it, threadId, read = false) }
    }

    /** Fire-and-forget provider write for multiple messages. */
    private fun launchProviderWrites(
        messages: List<com.srwalter.sms.model.Message>,
        threadId: Long,
        read: Boolean,
    ) {
        if (messages.isEmpty()) return
        providerWriteScope.launch {
            try {
                for (m in messages) {
                    m.providerSmsId?.let { telephonySmsWriter.markRead(it, read) }
                }
            } catch (_: Throwable) {
                // fire-and-forget; Room is source of truth
            }
        }
    }

    /** Fire-and-forget single provider write. */
    private fun launchSingleProviderWrite(providerSmsId: Long?, threadId: Long, read: Boolean) {
        providerSmsId ?: return
        providerWriteScope.launch {
            try {
                telephonySmsWriter.markRead(providerSmsId, read)
            } catch (_: Throwable) {
                // fire-and-forget; Room is source of truth
            }
        }
    }

}
