package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsProviderInsertResult
import com.srwalter.sms.domain.ports.MmsSendRequest
import com.srwalter.sms.domain.ports.MmsSendResult
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.domain.ports.TelephonyMmsWriter
import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.AttachmentDraft
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.InboundMmsDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.MessageType
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.OutboundMmsDraft
import com.srwalter.sms.model.ThreadSummary
import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.domain.ports.ResolvedContact
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SendMmsUseCaseTest {

    @Test
    fun rejectsEmptyRecipients() = runBlocking {
        val uc = buildUseCase()
        val r = uc.send(recipients = emptyList(), body = "hi")
        assertTrue(r.result is MmsSendResult.Failed)
        assertEquals("no_recipients", (r.result as MmsSendResult.Failed).detail)
    }

    @Test
    fun rejectsInvalidRecipientsAndNormalizesValid() = runBlocking {
        val uc = buildUseCase()
        val bad = uc.send(recipients = listOf("Alice", "12"), body = "hi", force = true)
        assertTrue(bad.result is MmsSendResult.Failed)
        assertTrue((bad.result as MmsSendResult.Failed).detail.startsWith("invalid_recipients"))

        val transport = FakeTransport(MmsSendResult.Ok(1L))
        val ok = SendMmsUseCase(
            messageRepository = FakeMessages(),
            telephonyMmsWriter = FakeWriter(),
            transport = transport,
            featureFlags = FakeFlags(true),
        ).send(
            recipients = listOf("502-555-1212", "+15025551212"),
            body = "hi",
            force = true,
        )
        assertTrue(ok.result is MmsSendResult.Ok)
        // Deduped to one E.164 destination
        assertEquals(listOf("+15025551212"), transport.lastRecipients)
    }

    @Test
    fun rejectsOversize() = runBlocking {
        val uc = buildUseCase()
        val big = AttachmentDraft(0, "image/jpeg", "x.jpg", "/x", MmsSizeLimits.MAX_TOTAL_BYTES + 10L)
        val r = uc.send(listOf("+15551212"), body = "", parts = listOf(big), force = true)
        assertTrue(r.result is MmsSendResult.Failed)
    }

    @Test
    fun sendsAndMarksSent() = runBlocking {
        val messages = FakeMessages()
        val transport = FakeTransport(MmsSendResult.Ok(99L))
        val uc = SendMmsUseCase(
            messageRepository = messages,
            telephonyMmsWriter = FakeWriter(),
            transport = transport,
            featureFlags = FakeFlags(true),
        )
        val r = uc.send(
            recipients = listOf("+15551212", "+15553434"),
            body = "hello group",
            parts = listOf(AttachmentDraft(0, "image/jpeg", "a.jpg", "/tmp/a.jpg", 100)),
            force = true,
        )
        assertTrue(r.result is MmsSendResult.Ok)
        assertEquals(MessageStatus.SENT, r.message!!.status)
        assertEquals(MessageType.MMS, r.message!!.type)
        assertEquals(1, transport.sendCalls)
    }

    private fun buildUseCase() = SendMmsUseCase(
        messageRepository = FakeMessages(),
        telephonyMmsWriter = FakeWriter(),
        transport = FakeTransport(MmsSendResult.Ok(1L)),
        featureFlags = FakeFlags(true),
    )

    private class FakeFlags(private val on: Boolean) : MmsFeatureFlags {
        override fun isMmsEnabled() = on
        override suspend fun setMmsEnabled(enabled: Boolean) = Unit
        override fun observeMmsEnabled() = flowOf(on)
    }

    private class FakeWriter : TelephonyMmsWriter {
        override suspend fun insertInbox(
            address: String,
            subject: String?,
            body: String,
            timestampMs: Long,
            subscriptionId: Int,
            parts: List<AttachmentDraft>,
            recipients: List<String>,
        ) = MmsProviderInsertResult(1L, 2L, emptyList(), true)

        override suspend fun insertOutbox(
            recipients: List<String>,
            subject: String?,
            body: String,
            timestampMs: Long,
            subscriptionId: Int,
            parts: List<AttachmentDraft>,
        ) = MmsProviderInsertResult(10L, 20L, listOf(1L), true)
    }

    private class FakeTransport(private val sendResult: MmsSendResult) : MmsTransport {
        var sendCalls = 0
        var lastRecipients: List<String> = emptyList()
        override suspend fun download(pending: MmsPending, allowRoaming: Boolean) =
            MmsDownloadResult.Failed("n/a", false)

        override suspend fun send(request: MmsSendRequest): MmsSendResult {
            sendCalls++
            lastRecipients = request.recipients
            return sendResult
        }
    }

    private class FakeMessages : MessageRepository {
        private var nextId = 1L
        private val store = mutableMapOf<Long, Message>()

        override suspend fun findByIdempotencyKey(key: String) = store.values.find { it.idempotencyKey == key }
        override suspend fun upsertInbound(msg: InboundMessageDraft) = error("n/a")
        override suspend fun upsertInboundMms(msg: InboundMmsDraft) = error("n/a")
        override suspend fun upsertOutbound(msg: OutboundMessageDraft) = error("n/a")
        override suspend fun upsertOutboundMms(msg: OutboundMmsDraft): Message {
            val m = Message(
                id = nextId++,
                threadId = 7,
                providerMmsId = msg.providerMmsId,
                idempotencyKey = msg.idempotencyKey,
                type = MessageType.MMS,
                direction = Direction.OUT,
                senderAddress = msg.address,
                body = msg.body,
                subject = msg.subject,
                timestamp = msg.timestamp,
                status = msg.status,
            )
            store[m.id] = m
            return m
        }

        override suspend fun updateMessageStatus(
            messageId: Long,
            status: MessageStatus,
            providerMmsId: Long?,
        ) {
            store[messageId]?.let {
                store[messageId] = it.copy(
                    status = status,
                    providerMmsId = providerMmsId ?: it.providerMmsId,
                )
            }
        }

        override fun observeAttachmentsForThread(threadId: Long) = flowOf(emptyList<Attachment>())
        override suspend fun listAttachments(messageId: Long) = emptyList<Attachment>()
        override suspend fun markRead(threadId: Long, read: Boolean) = Unit
        override suspend fun markMessageRead(messageId: Long, read: Boolean) = Unit
        override suspend fun deleteMessage(messageId: Long) = Unit
        override suspend fun deleteThread(threadId: Long) = Unit
        override suspend fun deleteAllThreads(folder: com.srwalter.sms.model.Folder) = Unit
        override suspend fun setFolderOverride(threadId: Long, folder: Folder?) = Unit
        override suspend fun setSnooze(threadId: Long, untilEpochMillis: Long?) = Unit
        override suspend fun setThreadCustomTitle(threadId: Long, title: String?) = Unit
        override suspend fun recomputeThreadFolder(threadId: Long) = Unit
        override fun observeThreads(folder: Folder) = flowOf(emptyList<ThreadSummary>())
        override fun observeMessages(threadId: Long) = flowOf(emptyList<Message>())
        override suspend fun getThread(threadId: Long) =
            ThreadSummary(id = threadId, normalizedAddressKey = "k", folder = Folder.INBOX)
        override suspend fun getThreadByAddressKey(normalizedAddressKey: String) = null
        override suspend fun getParticipants(threadId: Long): List<com.srwalter.sms.model.Participant> = emptyList()
        override suspend fun getMessage(messageId: Long) = store[messageId]
        override suspend fun listMessagesForThread(threadId: Long) = emptyList<Message>()
        override suspend fun linkContact(
            threadId: Long,
            address: String,
            contactId: Long?,
            displayName: String?,
            photoUri: String?,
        ) = Unit
        override suspend fun importHistoryBatch(rows: List<com.srwalter.sms.domain.ports.HistoryImportRow>) = 0
        override suspend fun importMmsHistoryBatch(rows: List<com.srwalter.sms.domain.ports.HistoryMmsImportRow>) = 0
        override suspend fun rekeyAndMergeDuplicateThreads() = 0
        override suspend fun refreshContactLinks(resolve: suspend (String) -> ResolvedContact?) = 0
        override suspend fun listAllAttachmentLocalPaths() = emptyList<String>()
        override suspend fun listNeedingProviderSync() = emptyList<Message>()
        override suspend fun listPlaceholderMms() = emptyList<Message>()
        override suspend fun listRecentOneToOneInboundMms(sinceEpochMs: Long) = emptyList<Message>()
        override suspend fun replaceMessageBodyAndAttachments(
            messageId: Long,
            body: String,
            attachments: List<AttachmentDraft>,
        ) = Unit
        override suspend fun rethreadMessage(
            messageId: Long,
            recipients: List<String>,
            providerThreadId: Long?,
        ): Long? = null

        override suspend fun backfillReactionsFromBodies(): Int = 0

        override suspend fun reactToMessage(targetMessageId: Long, emoji: String): Message? = null
    }
}
