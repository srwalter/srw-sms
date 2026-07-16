package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.ContactSuggestion
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsAckSender
import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsPartFileWriter
import com.srwalter.sms.domain.ports.MmsPduParser
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.ParsedMmsPart
import com.srwalter.sms.domain.ports.ParsedRetrieveConf
import com.srwalter.sms.domain.ports.ResolvedContact
import com.srwalter.sms.domain.ports.TelephonyMmsWriter
import com.srwalter.sms.domain.ports.MmsProviderInsertResult
import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.AttachmentDraft
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.InboundMmsDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.MessageType
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.OutboundMmsDraft
import com.srwalter.sms.model.ThreadSummary
import com.srwalter.sms.model.Direction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadMmsUseCaseTest {

    @Test
    fun failsWhenFeatureDisabledUnlessForced() = runBlocking {
        val repo = FakePendingRepo(samplePending(1))
        val transport = FakeTransport(MmsDownloadResult.Ok(byteArrayOf(1, 2), "/tmp/x"))
        val useCase = buildUseCase(repo, transport, enabled = false)

        val blocked = useCase.download(1, force = false)
        assertTrue(blocked is MmsDownloadResult.Failed)
        assertEquals("mms_feature_disabled", (blocked as MmsDownloadResult.Failed).detail)

        val ok = useCase.download(1, force = true)
        assertTrue(ok is MmsDownloadResult.Ok)
        // Successful ingest deletes the pending queue row.
        assertEquals(null, repo.getById(1))
    }

    @Test
    fun marksWaitingForMobileData() = runBlocking {
        val repo = FakePendingRepo(samplePending(2))
        val transport = FakeTransport(MmsDownloadResult.WaitingForMobileData("no_mms_network"))
        val useCase = buildUseCase(repo, transport, enabled = true)

        val r = useCase.download(2)
        assertTrue(r is MmsDownloadResult.WaitingForMobileData)
        assertEquals(MmsPendingStatus.WAITING_FOR_MOBILE_DATA, repo.getById(2)!!.status)
    }

    @Test
    fun expiresWithoutCallingTransport() = runBlocking {
        val repo = FakePendingRepo(samplePending(3).copy(expiryEpochMs = 1L))
        val transport = FakeTransport(MmsDownloadResult.Ok(byteArrayOf(), "/x")).also { it.calls = 0 }
        val useCase = buildUseCase(repo, transport, enabled = true)

        val r = useCase.download(3)
        assertTrue(r is MmsDownloadResult.Failed)
        assertEquals("expired", (r as MmsDownloadResult.Failed).detail)
        assertEquals(0, transport.calls)
        assertEquals(MmsPendingStatus.FAILED, repo.getById(3)!!.status)
    }

    @Test
    fun retryableFailureKeepsPendingUntilMaxAttempts() = runBlocking {
        val repo = FakePendingRepo(samplePending(4).copy(attemptCount = 0))
        val transport = FakeTransport(MmsDownloadResult.Failed("http_500", retryable = true))
        val useCase = buildUseCase(repo, transport, enabled = true, maxAttempts = 2)

        useCase.download(4)
        assertEquals(MmsPendingStatus.PENDING, repo.getById(4)!!.status)
        assertEquals(1, repo.getById(4)!!.attemptCount)

        useCase.download(4)
        assertEquals(MmsPendingStatus.FAILED, repo.getById(4)!!.status)
        assertEquals(2, repo.getById(4)!!.attemptCount)
    }

    @Test
    fun successfulDownloadIngestsMessage() = runBlocking {
        val repo = FakePendingRepo(samplePending(5))
        val pdu = "text/plainhello MMS".toByteArray()
        val transport = FakeTransport(MmsDownloadResult.Ok(pdu, "/tmp/rc.bin"))
        val messages = FakeMessageRepo()
        val useCase = buildUseCase(repo, transport, enabled = true, messages = messages)

        val r = useCase.download(5)
        assertTrue(r is MmsDownloadResult.Ok)
        assertEquals(1, messages.inboundMms.size)
        // Pending queue cleaned up after ingest into a conversation.
        assertEquals(null, repo.getById(5))
    }

    private fun samplePending(id: Long) = MmsPending(
        id = id,
        transactionId = "t$id",
        contentLocation = "http://mmsc.example/m/$id",
        fromAddress = "+15551212",
        subject = null,
        expiryEpochMs = null,
        sizeBytes = null,
        subscriptionId = 1,
        status = MmsPendingStatus.PENDING,
        receivedAtEpochMs = 1_700_000_000_000L,
    )

    private fun buildUseCase(
        repo: FakePendingRepo,
        transport: FakeTransport,
        enabled: Boolean,
        maxAttempts: Int = 5,
        messages: FakeMessageRepo = FakeMessageRepo(),
    ): DownloadMmsUseCase {
        val ingest = IngestDownloadedMmsUseCase(
            pendingRepository = repo,
            messageRepository = messages,
            pduParser = object : MmsPduParser {
                override fun parseRetrieveConf(bytes: ByteArray) = ParsedRetrieveConf(
                    fromAddress = "+15551212",
                    subject = "Hi",
                    transactionId = "tx",
                    parts = listOf(
                        ParsedMmsPart("text/plain", "body.txt", "hello".toByteArray()),
                    ),
                )
            },
            partFileWriter = object : MmsPartFileWriter {
                override fun writeParts(parts: List<ParsedMmsPart>) = parts.mapIndexed { i, p ->
                    AttachmentDraft(i, p.contentType, p.name ?: "p$i", "/tmp/p$i", p.data.size.toLong())
                }
            },
            telephonyMmsWriter = object : TelephonyMmsWriter {
                override suspend fun insertInbox(
                    address: String,
                    subject: String?,
                    body: String,
                    timestampMs: Long,
                    subscriptionId: Int,
                    parts: List<AttachmentDraft>,
                    recipients: List<String>,
                ) = MmsProviderInsertResult(100L, 200L, listOf(1L), true)

                override suspend fun insertOutbox(
                    recipients: List<String>,
                    subject: String?,
                    body: String,
                    timestampMs: Long,
                    subscriptionId: Int,
                    parts: List<AttachmentDraft>,
                ) = MmsProviderInsertResult(1L, 2L, emptyList(), true)
            },
            contactRepository = object : ContactRepository {
                override suspend fun resolve(address: String): ResolvedContact? = null
                override suspend fun search(query: String, limit: Int) =
                    emptyList<ContactSuggestion>()
                override fun observeContactLinkage(): Flow<Unit> = flowOf(Unit)
            },
            spamClassifier = SpamClassifier(),
            notifier = object : Notifier {
                override fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder) = Unit
                override fun cancelThread(threadId: Long) = Unit
            },
            ackSender = object : MmsAckSender {
                override suspend fun sendNotifyResp(
                    contentLocation: String,
                    transactionId: String,
                    subscriptionId: Int,
                ) = true
            },
        )
        return DownloadMmsUseCase(
            pendingRepository = repo,
            transport = transport,
            featureFlags = FakeFlags(enabled),
            ingestDownloadedMms = ingest,
            maxAttempts = maxAttempts,
        )
    }

    private class FakeFlags(private val enabled: Boolean) : MmsFeatureFlags {
        override fun isMmsEnabled(): Boolean = enabled
        override suspend fun setMmsEnabled(enabled: Boolean) = Unit
        override fun observeMmsEnabled(): Flow<Boolean> = flowOf(enabled)
    }

    private class FakeTransport(
        private val result: MmsDownloadResult,
    ) : MmsTransport {
        var calls = 0
        override suspend fun download(pending: MmsPending, allowRoaming: Boolean): MmsDownloadResult {
            calls++
            return result
        }

        override suspend fun send(request: com.srwalter.sms.domain.ports.MmsSendRequest) =
            com.srwalter.sms.domain.ports.MmsSendResult.Failed("n/a", false)
    }

    private class FakePendingRepo(initial: MmsPending) : MmsPendingRepository {
        private val store = mutableMapOf(initial.id to initial)

        override suspend fun insert(pending: MmsPending): Long = pending.id
        override suspend fun findByTransactionId(transactionId: String): MmsPending? = null
        override suspend fun findByContentLocation(url: String): MmsPending? = null
        override fun observeAll(): Flow<List<MmsPending>> = MutableStateFlow(store.values.toList())
        override fun observeIncomplete(): Flow<List<MmsPending>> =
            MutableStateFlow(
                store.values.filterNot {
                    it.status == MmsPendingStatus.DOWNLOADED && it.messageId != null
                }.toList(),
            )
        override fun observePendingCount(): Flow<Int> = flowOf(store.size)
        override suspend fun updateStatus(id: Long, status: MmsPendingStatus, detail: String?) {
            store[id] = store.getValue(id).copy(status = status, statusDetail = detail)
        }
        override suspend fun listByStatus(status: MmsPendingStatus): List<MmsPending> =
            store.values.filter { it.status == status }
        override suspend fun getById(id: Long): MmsPending? = store[id]
        override suspend fun markDownloading(id: Long) {
            val cur = store.getValue(id)
            store[id] = cur.copy(
                status = MmsPendingStatus.DOWNLOADING,
                attemptCount = cur.attemptCount + 1,
            )
        }
        override suspend fun markDownloadResult(
            id: Long,
            status: MmsPendingStatus,
            detail: String?,
            localPath: String?,
            attempts: Int,
            messageId: Long?,
        ) {
            store[id] = store.getValue(id).copy(
                status = status,
                statusDetail = detail,
                localPath = localPath,
                attemptCount = attempts,
                messageId = messageId ?: store.getValue(id).messageId,
            )
        }
        override suspend fun delete(id: Long) {
            store.remove(id)
        }
    }

    private class FakeMessageRepo : MessageRepository {
        val inboundMms = mutableListOf<InboundMmsDraft>()
        private var nextId = 1L
        private val byKey = mutableMapOf<String, Message>()

        override suspend fun findByIdempotencyKey(key: String): Message? = byKey[key]
        override suspend fun upsertInbound(msg: InboundMessageDraft): Message = error("not used")
        override suspend fun upsertInboundMms(msg: InboundMmsDraft): Message {
            inboundMms += msg
            val m = Message(
                id = nextId++,
                threadId = 9L,
                providerMmsId = msg.providerMmsId,
                idempotencyKey = msg.idempotencyKey,
                type = MessageType.MMS,
                direction = Direction.IN,
                senderAddress = msg.senderAddress,
                body = msg.body,
                subject = msg.subject,
                timestamp = msg.timestamp,
                status = MessageStatus.RECEIVED,
            )
            byKey[msg.idempotencyKey] = m
            return m
        }
        override suspend fun upsertOutbound(msg: OutboundMessageDraft): Message = error("not used")
        override suspend fun upsertOutboundMms(msg: OutboundMmsDraft): Message = error("not used")
        override suspend fun updateMessageStatus(
            messageId: Long,
            status: MessageStatus,
            providerMmsId: Long?,
        ) = Unit
        override fun observeAttachmentsForThread(threadId: Long): Flow<List<Attachment>> = flowOf(emptyList())
        override suspend fun listAttachments(messageId: Long): List<Attachment> = emptyList()
        override suspend fun markRead(threadId: Long, read: Boolean) = Unit
        override suspend fun markMessageRead(messageId: Long, read: Boolean) = Unit
        override suspend fun deleteMessage(messageId: Long) = Unit
        override suspend fun deleteThread(threadId: Long) = Unit
        override suspend fun deleteAllThreads(folder: com.srwalter.sms.model.Folder) = Unit
        override suspend fun setFolderOverride(threadId: Long, folder: Folder?) = Unit
        override suspend fun setSnooze(threadId: Long, untilEpochMillis: Long?) = Unit
        override suspend fun setThreadCustomTitle(threadId: Long, title: String?) = Unit
        override suspend fun recomputeThreadFolder(threadId: Long) = Unit
        override fun observeThreads(folder: Folder): Flow<List<ThreadSummary>> = flowOf(emptyList())
        override fun observeMessages(threadId: Long): Flow<List<Message>> = flowOf(emptyList())
        override suspend fun getThread(threadId: Long): ThreadSummary? =
            ThreadSummary(id = threadId, normalizedAddressKey = "k", folder = Folder.INBOX)
        override suspend fun getThreadByAddressKey(normalizedAddressKey: String): ThreadSummary? = null
        override suspend fun getParticipants(threadId: Long): List<com.srwalter.sms.model.Participant> = emptyList()
        override suspend fun getMessage(messageId: Long): Message? = byKey.values.find { it.id == messageId }
        override suspend fun listMessagesForThread(threadId: Long): List<Message> = emptyList()
        override suspend fun linkContact(
            threadId: Long,
            address: String,
            contactId: Long?,
            displayName: String?,
            photoUri: String?,
        ) = Unit
        override suspend fun importHistoryBatch(rows: List<com.srwalter.sms.domain.ports.HistoryImportRow>): Int = 0
        override suspend fun importMmsHistoryBatch(rows: List<com.srwalter.sms.domain.ports.HistoryMmsImportRow>): Int = 0
        override suspend fun rekeyAndMergeDuplicateThreads(): Int = 0
        override suspend fun refreshContactLinks(resolve: suspend (String) -> ResolvedContact?): Int = 0
        override suspend fun listAllAttachmentLocalPaths(): List<String> = emptyList()
        override suspend fun listNeedingProviderSync(): List<Message> = emptyList()
        override suspend fun listPlaceholderMms(): List<Message> = emptyList()
        override suspend fun listRecentOneToOneInboundMms(sinceEpochMs: Long): List<Message> = emptyList()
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
