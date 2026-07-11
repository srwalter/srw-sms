package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.model.Direction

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
}
