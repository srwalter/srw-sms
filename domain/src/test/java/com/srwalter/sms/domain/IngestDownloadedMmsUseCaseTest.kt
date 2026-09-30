package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsAckSender
import com.srwalter.sms.domain.ports.MmsPartFileWriter
import com.srwalter.sms.domain.ports.MmsPduParser
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.MmsProviderInsertResult
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.ParsedMmsPart
import com.srwalter.sms.domain.ports.ParsedRetrieveConf
import com.srwalter.sms.domain.ports.ResolvedContact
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
import com.srwalter.sms.model.MmsPendingStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IngestDownloadedMmsUseCaseTest {

    @Test
    fun ingestsTextAndImageParts() = runBlocking {
        val pending = MmsPending(
            id = 1,
            transactionId = "tx1",
            contentLocation = "http://mmsc.example/m/1",
            fromAddress = "+15550001111",
            subject = "Photo",
            expiryEpochMs = null,
            sizeBytes = 100,
            subscriptionId = 1,
            status = MmsPendingStatus.DOWNLOADED,
            receivedAtEpochMs = 1_700_000_000_000L,
            localPath = "/tmp/rc.bin",
        )
        val pendingRepo = object : MmsPendingRepository by EmptyPendingRepo {
            private var row: MmsPending? = pending
            var deleted = false
            override suspend fun getById(id: Long) = row?.takeIf { it.id == id }
            override suspend fun markDownloadResult(
                id: Long,
                status: MmsPendingStatus,
                detail: String?,
                localPath: String?,
                attempts: Int,
                messageId: Long?,
            ) {
                row = row?.copy(
                    status = status,
                    statusDetail = detail,
                    localPath = localPath,
                    attemptCount = attempts,
                    messageId = messageId,
                )
            }
            override suspend fun delete(id: Long) {
                deleted = true
                row = null
            }
        }
        val messages = RecordingMessageRepo()
        var acked = false
        val useCase = IngestDownloadedMmsUseCase(
            pendingRepository = pendingRepo,
            messageRepository = messages,
            pduParser = object : MmsPduParser {
                override fun parseRetrieveConf(bytes: ByteArray) = ParsedRetrieveConf(
                    fromAddress = "+15550001111",
                    subject = "Photo",
                    transactionId = "tx1",
                    parts = listOf(
                        ParsedMmsPart("text/plain", "a.txt", "See attached".toByteArray()),
                        ParsedMmsPart("image/jpeg", "p.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())),
                    ),
                )
            },
            partFileWriter = object : MmsPartFileWriter {
                override fun writeParts(parts: List<ParsedMmsPart>) = parts.mapIndexed { i, p ->
                    AttachmentDraft(i, p.contentType, p.name ?: "p", "/files/p$i", p.data.size.toLong())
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
                ) = MmsProviderInsertResult(55L, 66L, listOf(1L, 2L), true)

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
                override suspend fun resolve(address: String) = null
                override suspend fun search(query: String, limit: Int) =
                    emptyList<com.srwalter.sms.domain.ports.ContactSuggestion>()
                override fun observeContactLinkage() = flowOf(Unit)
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
                ): Boolean {
                    acked = true
                    return true
                }
            },
        )

        val result = useCase.ingest(1, pduBytes = byteArrayOf(1, 2, 3))
        assertFalse(result.duplicate)
        assertEquals("ok", result.detail)
        assertNotNull(result.message)
        assertEquals(MessageType.MMS, result.message!!.type)
        assertEquals("See attached", result.message!!.body)
        assertEquals(1, messages.drafts.size)
        assertEquals(2, messages.drafts.first().attachments.size)
        assertTrue(acked)
        assertEquals(55L, messages.drafts.first().providerMmsId)
        assertTrue("pending row should be deleted after successful ingest", pendingRepo.deleted)
        assertEquals(null, pendingRepo.getById(1))
    }

    @Test
    fun mmsReactionToOutboundTarget_notifies() = runBlocking {
        val messages = RecordingMessageRepo()
        val notifier = RecordingNotifier()
        // Thread 7: a message we sent (Direction.OUT).
        messages.seed(Message(
            id = 200,
            threadId = 7,
            idempotencyKey = "out-target",
            type = MessageType.MMS,
            direction = Direction.OUT,
            senderAddress = "+15550009999",
            body = "Football viewing will be available",
            timestamp = 1_000_000L,
        ))
        val result = ingestMmsPart(
            messageRepository = messages,
            notifier = notifier,
            body = "\u200B❤️\u200B to “ Football viewing will be available ”",
            transactionId = "txReactOut",
        )
        assertEquals("ok", result.detail)
        assertTrue(messages.drafts.single().idempotencyKey != "out-target")
        assertEquals(Direction.OUT, messages.getMessage(200)!!.direction)
        assertEquals(200L, result.message!!.reactionToMessageId)
        assertEquals(listOf(result.message), notifier.posted)
    }

    @Test
    fun mmsReactionToInboundTarget_doesNotNotify() = runBlocking {
        val messages = RecordingMessageRepo()
        val notifier = RecordingNotifier()
        // Thread 7: a message sent by another group member (Direction.IN).
        messages.seed(Message(
            id = 201,
            threadId = 7,
            idempotencyKey = "in-target",
            type = MessageType.MMS,
            direction = Direction.IN,
            senderAddress = "+15550001122",
            body = "Football viewing will be available",
            timestamp = 2_000_000L,
        ))
        val result = ingestMmsPart(
            messageRepository = messages,
            notifier = notifier,
            body = "\u200B❤️\u200B to “ Football viewing will be available ”",
            transactionId = "txReactIn",
        )
        assertEquals("ok", result.detail)
        assertEquals(201L, result.message!!.reactionToMessageId)
        assertTrue("reaction to an inbound bubble must not notify", notifier.posted.isEmpty())
    }

    @Test
    fun mmsReactionWithUnresolvedTarget_doesNotNotify() = runBlocking {
        val messages = RecordingMessageRepo().apply { failTargetLookups = true }
        val notifier = RecordingNotifier()
        val result = ingestMmsPart(
            messageRepository = messages,
            notifier = notifier,
            body = "❤️ to “ Football viewing will be available ”",
            transactionId = "txReactMissing",
        )
        assertEquals("ok", result.detail)
        assertEquals(null, result.message!!.reactionToMessageId)
        assertTrue("reaction with unknown target must not notify", notifier.posted.isEmpty())
    }

    /** Ingest one use case round with a single text/plain part. */
    private suspend fun ingestMmsPart(
        messageRepository: RecordingMessageRepo,
        notifier: Notifier,
        body: String,
        transactionId: String,
    ): IngestMmsMessageResult {
        val pending = MmsPending(
            id = 1,
            transactionId = transactionId,
            contentLocation = "http://mmsc.example/m/1",
            fromAddress = "+15550001111",
            subject = null,
            expiryEpochMs = null,
            sizeBytes = body.length.toLong(),
            subscriptionId = 1,
            status = MmsPendingStatus.DOWNLOADED,
            receivedAtEpochMs = 1_700_000_000_000L,
            localPath = "/tmp/rc.bin",
        )
        val pendingRepo = object : MmsPendingRepository by EmptyPendingRepo {
            private var row: MmsPending? = pending
            override suspend fun getById(id: Long) = row?.takeIf { it.id == id }
            override suspend fun markDownloadResult(
                id: Long,
                status: MmsPendingStatus,
                detail: String?,
                localPath: String?,
                attempts: Int,
                messageId: Long?,
            ) {
                row = row?.copy(
                    status = status,
                    statusDetail = detail,
                    localPath = localPath,
                    attemptCount = attempts,
                    messageId = messageId,
                )
            }
            override suspend fun delete(id: Long) {
                row = null
            }
        }
        val useCase = IngestDownloadedMmsUseCase(
            pendingRepository = pendingRepo,
            messageRepository = messageRepository,
            pduParser = object : MmsPduParser {
                override fun parseRetrieveConf(bytes: ByteArray) = ParsedRetrieveConf(
                    fromAddress = "+15550001111",
                    subject = null,
                    transactionId = transactionId,
                    parts = listOf(ParsedMmsPart("text/plain", "a.txt", body.toByteArray())),
                )
            },
            partFileWriter = object : MmsPartFileWriter {
                override fun writeParts(parts: List<ParsedMmsPart>) = parts.mapIndexed { i, p ->
                    AttachmentDraft(i, p.contentType, p.name ?: "p", "/files/p$i", p.data.size.toLong())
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
                ) = MmsProviderInsertResult(55L, 66L, listOf(1L), true)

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
                override suspend fun resolve(address: String) = null
                override suspend fun search(query: String, limit: Int) =
                    emptyList<com.srwalter.sms.domain.ports.ContactSuggestion>()
                override fun observeContactLinkage() = flowOf(Unit)
            },
            spamClassifier = SpamClassifier(),
            notifier = notifier,
            ackSender = object : MmsAckSender {
                override suspend fun sendNotifyResp(
                    contentLocation: String,
                    transactionId: String,
                    subscriptionId: Int,
                ) = true
            },
        )
        return useCase.ingest(1, pduBytes = byteArrayOf(1, 2, 3))
    }

    private object EmptyPendingRepo : MmsPendingRepository {
        override suspend fun insert(pending: MmsPending) = 0L
        override suspend fun findByTransactionId(transactionId: String) = null
        override suspend fun findByContentLocation(url: String) = null
        override fun observeAll(): Flow<List<MmsPending>> = flowOf(emptyList())
        override fun observeIncomplete(): Flow<List<MmsPending>> = flowOf(emptyList())
        override fun observePendingCount(): Flow<Int> = flowOf(0)
        override suspend fun updateStatus(id: Long, status: MmsPendingStatus, detail: String?) = Unit
        override suspend fun listByStatus(status: MmsPendingStatus) = emptyList<MmsPending>()
        override suspend fun getById(id: Long) = null
        override suspend fun markDownloading(id: Long) = Unit
        override suspend fun markDownloadResult(
            id: Long,
            status: MmsPendingStatus,
            detail: String?,
            localPath: String?,
            attempts: Int,
            messageId: Long?,
        ) = Unit
        override suspend fun delete(id: Long) = Unit
    }

    private class RecordingMessageRepo : MessageRepository {
        val drafts = mutableListOf<InboundMmsDraft>()
        /** Reactions parsed at upsert + linked against existing rows (mirrors the real repo). */
        private val stored = mutableListOf<Message>()
        private var seq = 100L
        /** When true, `getMessage` returns null (failure mode: target row unavailable). */
        var failTargetLookups = false

        /** Pre-populate an existing thread-7 message (e.g. a reaction target). */
        fun seed(m: Message) {
            stored += m
        }

        override suspend fun findByIdempotencyKey(key: String): Message? =
            stored.firstOrNull { it.idempotencyKey == key }

        override suspend fun upsertInbound(msg: InboundMessageDraft): Message = error("n/a")
        override suspend fun upsertInboundMms(msg: InboundMmsDraft): Message {
            drafts += msg
            val reaction = ReactionParser.parse(msg.body)
            val targetId = reaction?.let {
                stored.filter { m -> m.threadId == 7L && !m.isReaction }
                    .sortedByDescending { m -> m.timestamp }
                    .firstOrNull { m ->
                        ReactionParser.normalizeText(m.body) == ReactionParser.normalizeText(it.targetBody)
                    }?.id
            }
            val m = Message(
                id = seq++,
                threadId = 7,
                providerMmsId = msg.providerMmsId,
                idempotencyKey = msg.idempotencyKey,
                type = MessageType.MMS,
                direction = Direction.IN,
                senderAddress = msg.senderAddress,
                body = msg.body,
                subject = msg.subject,
                timestamp = msg.timestamp,
                status = MessageStatus.RECEIVED,
                reactionEmoji = reaction?.emoji,
                reactionToMessageId = targetId,
            )
            stored += m
            return m
        }
        override suspend fun upsertOutbound(msg: OutboundMessageDraft): Message = error("n/a")
        override suspend fun upsertOutboundMms(msg: com.srwalter.sms.model.OutboundMmsDraft): Message = error("n/a")
        override suspend fun updateMessageStatus(
            messageId: Long,
            status: MessageStatus,
            providerMmsId: Long?,
        ) = Unit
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
        override suspend fun getMessage(messageId: Long): Message? =
            stored.firstOrNull { it.id == messageId }?.takeUnless { failTargetLookups }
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

    private class RecordingNotifier : Notifier {
        val posted = mutableListOf<Message>()
        override fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder) {
            posted += message
        }
        override fun cancelThread(threadId: Long) = Unit
    }
}
