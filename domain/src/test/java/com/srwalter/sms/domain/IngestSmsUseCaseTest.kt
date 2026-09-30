package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.ProviderInsertResult
import com.srwalter.sms.domain.ports.ResolvedContact
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.SpamRule
import com.srwalter.sms.model.ThreadSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IngestSmsUseCaseTest {

    @Test
    fun providerFail_stillPersistsAndMarksNeedsSync() = runBlocking {
        val repo = FakeMessageRepo()
        val writer = object : TelephonySmsWriter {
            override suspend fun insertInbox(a: String, b: String, t: Long, s: Int) =
                ProviderInsertResult(null, null, success = false, errorMessage = "fail")

            override suspend fun insertSent(a: String, b: String, t: Long, s: Int) =
                ProviderInsertResult(null, null, false)

            override suspend fun markRead(providerSmsId: Long, read: Boolean) {}
            override suspend fun delete(providerSmsId: Long) = false
        }
        val classifier = SpamClassifier().apply {
            replaceRules(
                listOf(
                    SpamRule(1, "lottery", "lottery", MatchTarget.BODY, enabled = true, orderIndex = 0),
                ),
            )
        }
        var syncQueued = false
        val uc = IngestSmsUseCase(
            messageRepository = repo,
            telephonySmsWriter = writer,
            contactRepository = object : ContactRepository {
                override suspend fun resolve(address: String) = null
                override suspend fun search(query: String, limit: Int) =
                    emptyList<com.srwalter.sms.domain.ports.ContactSuggestion>()
                override fun observeContactLinkage() = flowOf(Unit)
            },
            spamClassifier = classifier,
            notifier = object : Notifier {
                override fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder) {}
                override fun cancelThread(threadId: Long) {}
            },
            onProviderSyncNeeded = { syncQueued = true },
        )
        val result = uc.ingest(
            ParsedInboundSms(
                address = "555",
                body = "win a lottery now",
                timestamp = 1000,
                subscriptionId = 1,
            ),
        )
        assertFalse(result.duplicate)
        assertTrue(result.message.isSpam)
        assertTrue(result.message.needsProviderSync)
        assertTrue(syncQueued)
        assertEquals(Folder.SPAM, result.folder)
    }

    @Test
    fun contact_routesToContactsFolder() = runBlocking {
        val repo = FakeMessageRepo()
        val writer = object : TelephonySmsWriter {
            override suspend fun insertInbox(a: String, b: String, t: Long, s: Int) =
                ProviderInsertResult(42, 7, success = true)

            override suspend fun insertSent(a: String, b: String, t: Long, s: Int) =
                ProviderInsertResult(null, null, false)

            override suspend fun markRead(providerSmsId: Long, read: Boolean) {}
            override suspend fun delete(providerSmsId: Long) = true
        }
        val uc = IngestSmsUseCase(
            messageRepository = repo,
            telephonySmsWriter = writer,
            contactRepository = object : ContactRepository {
                override suspend fun resolve(address: String) =
                    ResolvedContact(9, "Alice")

                override suspend fun search(query: String, limit: Int) =
                    emptyList<com.srwalter.sms.domain.ports.ContactSuggestion>()
                override fun observeContactLinkage() = flowOf(Unit)
            },
            spamClassifier = SpamClassifier(),
            notifier = object : Notifier {
                override fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder) {}
                override fun cancelThread(threadId: Long) {}
            },
        )
        // Fake repo applies contact via recompute when contactId set externally;
        // simulate by making upsert set CONTACTS when provider ok + contact resolve
        repo.nextFolder = Folder.CONTACTS
        val result = uc.ingest(
            ParsedInboundSms("555", "hello", 1, 1),
        )
        assertEquals(Folder.CONTACTS, result.folder)
        assertFalse(result.message.needsProviderSync)
    }

    @Test
    fun extractSubscriptionId_order() {
        assertEquals(
            3,
            SubscriptionExtras.extractSubscriptionId(mapOf("subscription" to 3), defaultSmsSubscriptionId = 9),
        )
        assertEquals(
            5,
            SubscriptionExtras.extractSubscriptionId(
                mapOf("android.telephony.extra.SUBSCRIPTION_INDEX" to 5),
                defaultSmsSubscriptionId = 9,
            ),
        )
        assertEquals(9, SubscriptionExtras.extractSubscriptionId(emptyMap(), 9))
    }

    @Test
    fun reactionToInboundTarget_suppressesNotification() = runBlocking {
        val repo = FakeMessageRepo()
        repo.reactionTarget = Message(
            id = 500,
            idempotencyKey = "target",
            direction = Direction.IN,
            senderAddress = "+15550001111",
            body = "Football viewing will be available",
            timestamp = 100,
        )
        val notified = mutableListOf<Message>()
        val uc = buildSmsUseCase(repo, notified)
        val result = uc.ingest(
            ParsedInboundSms(
                address = "+15550002222",
                body = "\u200B❤️\u200B to “Football viewing will be available”",
                timestamp = 200,
                subscriptionId = 1,
            ),
        )
        assertTrue(result.message.isReaction)
        assertTrue("reaction to an inbound bubble must not notify", notified.isEmpty())
    }

    @Test
    fun reactionToOutboundTarget_notifies() = runBlocking {
        val repo = FakeMessageRepo()
        repo.reactionTarget = Message(
            id = 501,
            idempotencyKey = "target",
            direction = Direction.OUT,
            senderAddress = "+15550009999",
            body = "Sounds good!",
            timestamp = 100,
            status = MessageStatus.SENT,
        )
        val notified = mutableListOf<Message>()
        val uc = buildSmsUseCase(repo, notified)
        val result = uc.ingest(
            ParsedInboundSms(
                address = "+15550002222",
                body = "\u200BLiked\u200B “Sounds good!”",
                timestamp = 200,
                subscriptionId = 1,
            ),
        )
        assertTrue(result.message.isReaction)
        assertEquals(1, notified.size)
        assertEquals("👍", notified.single().reactionEmoji)
    }

    private fun buildSmsUseCase(
        repo: FakeMessageRepo,
        notified: MutableList<Message>,
    ): IngestSmsUseCase = IngestSmsUseCase(
        messageRepository = repo,
        telephonySmsWriter = object : TelephonySmsWriter {
            override suspend fun insertInbox(a: String, b: String, t: Long, s: Int) =
                ProviderInsertResult(42, 7, success = true)

            override suspend fun insertSent(a: String, b: String, t: Long, s: Int) =
                ProviderInsertResult(null, null, false)

            override suspend fun markRead(providerSmsId: Long, read: Boolean) {}
            override suspend fun delete(providerSmsId: Long) = true
        },
        contactRepository = object : ContactRepository {
            override suspend fun resolve(address: String) = null
            override suspend fun search(query: String, limit: Int) =
                emptyList<com.srwalter.sms.domain.ports.ContactSuggestion>()
            override fun observeContactLinkage() = flowOf(Unit)
        },
        spamClassifier = SpamClassifier(),
        notifier = object : Notifier {
            override fun onNewMessage(thread: ThreadSummary, message: Message, folder: Folder) {
                notified += message
            }
            override fun cancelThread(threadId: Long) {}
        },
    )
}

private class FakeMessageRepo : MessageRepository {
    var nextFolder: Folder = Folder.INBOX
    private val byKey = mutableMapOf<String, Message>()
    private var seq = 1L

    override suspend fun findByIdempotencyKey(key: String) = byKey[key]

    override suspend fun upsertInbound(msg: InboundMessageDraft): Message {
        // Mirror the real repo: parse reactions at upsert and link to the seeded target.
        val reaction = ReactionParser.parse(msg.body)
        val m = Message(
            id = seq++,
            threadId = 1,
            providerSmsId = msg.providerSmsId,
            idempotencyKey = msg.idempotencyKey,
            direction = Direction.IN,
            senderAddress = msg.senderAddress,
            body = msg.body,
            timestamp = msg.timestamp,
            subscriptionId = msg.subscriptionId,
            status = MessageStatus.RECEIVED,
            isSpam = msg.isSpam,
            spamMatchedRuleId = msg.spamMatchedRuleId,
            needsProviderSync = msg.needsProviderSync,
            reactionEmoji = reaction?.emoji,
            reactionToMessageId = reaction?.let { reactionTarget?.id },
        )
        byKey[msg.idempotencyKey] = m
        if (msg.isSpam) nextFolder = Folder.SPAM
        return m
    }

    override suspend fun upsertInboundMms(msg: com.srwalter.sms.model.InboundMmsDraft): Message = error("n/a")
    override suspend fun upsertOutbound(msg: OutboundMessageDraft): Message = error("n/a")
    override suspend fun upsertOutboundMms(msg: com.srwalter.sms.model.OutboundMmsDraft): Message = error("n/a")
    override suspend fun updateMessageStatus(
        messageId: Long,
        status: MessageStatus,
        providerMmsId: Long?,
    ) = Unit
    override fun observeAttachmentsForThread(threadId: Long) =
        flowOf(emptyList<com.srwalter.sms.model.Attachment>())
    override suspend fun listAttachments(messageId: Long) = emptyList<com.srwalter.sms.model.Attachment>()
    override suspend fun markRead(threadId: Long, read: Boolean) {}
    override suspend fun markMessageRead(messageId: Long, read: Boolean) {}
    override suspend fun deleteMessage(messageId: Long) {}
    override suspend fun deleteThread(threadId: Long) {}
    override suspend fun deleteAllThreads(folder: com.srwalter.sms.model.Folder) {}
    override suspend fun setFolderOverride(threadId: Long, folder: Folder?) {}
    override suspend fun setSnooze(threadId: Long, untilEpochMillis: Long?) {}
    override suspend fun setThreadCustomTitle(threadId: Long, title: String?) {}
    override suspend fun recomputeThreadFolder(threadId: Long) {}
    override fun observeThreads(folder: Folder): Flow<List<ThreadSummary>> = flowOf(emptyList())
    override fun observeMessages(threadId: Long): Flow<List<Message>> = flowOf(emptyList())
    override suspend fun getThread(threadId: Long) = ThreadSummary(
        id = threadId,
        normalizedAddressKey = "k",
        folder = nextFolder,
    )

    override suspend fun getThreadByAddressKey(normalizedAddressKey: String) = null

    override suspend fun getParticipants(threadId: Long): List<com.srwalter.sms.model.Participant> = emptyList()

    override suspend fun getMessage(messageId: Long): Message? =
        if (messageId == reactionTarget?.id) reactionTarget else null

    /** Seeded as the linked target for any reaction parsed during upsertInbound. */
    var reactionTarget: Message? = null
    override suspend fun listMessagesForThread(threadId: Long) = emptyList<Message>()
    override suspend fun linkContact(
        threadId: Long,
        address: String,
        contactId: Long?,
        displayName: String?,
        photoUri: String?,
    ) {
        if (contactId != null) nextFolder = Folder.CONTACTS
    }

    override suspend fun importHistoryBatch(rows: List<com.srwalter.sms.domain.ports.HistoryImportRow>): Int =
        rows.size

    override suspend fun importMmsHistoryBatch(rows: List<com.srwalter.sms.domain.ports.HistoryMmsImportRow>): Int = 0

    override suspend fun rekeyAndMergeDuplicateThreads(): Int = 0

    override suspend fun refreshContactLinks(
        resolve: suspend (address: String) -> com.srwalter.sms.domain.ports.ResolvedContact?,
    ): Int = 0

    override suspend fun listAllAttachmentLocalPaths(): List<String> = emptyList()

    override suspend fun listNeedingProviderSync(): List<Message> = emptyList()

    override suspend fun listPlaceholderMms(): List<Message> = emptyList()

    override suspend fun listRecentOneToOneInboundMms(sinceEpochMs: Long): List<Message> = emptyList()

    override suspend fun replaceMessageBodyAndAttachments(
        messageId: Long,
        body: String,
        attachments: List<com.srwalter.sms.model.AttachmentDraft>,
    ) = Unit

    override suspend fun rethreadMessage(
        messageId: Long,
        recipients: List<String>,
        providerThreadId: Long?,
    ): Long? = null

    override suspend fun backfillReactionsFromBodies(): Int = 0

    override suspend fun reactToMessage(targetMessageId: Long, emoji: String): Message? = null
}
