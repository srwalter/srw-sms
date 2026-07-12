package com.srwalter.sms.domain

import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.Participant
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderRouterTest {

    private fun msg(
        direction: Direction,
        isSpam: Boolean,
        ts: Long,
        id: Long = ts,
    ) = Message(
        id = id,
        threadId = 1,
        idempotencyKey = "k$id",
        direction = direction,
        senderAddress = "+15551212",
        body = "hi",
        timestamp = ts,
        status = MessageStatus.RECEIVED,
        isSpam = isSpam,
    )

    @Test
    fun spamLatestInbound_goesToSpam() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = null,
            participants = listOf(Participant("+1", contactId = 9L)),
            messages = listOf(msg(Direction.IN, isSpam = true, ts = 2)),
        )
        assertEquals(Folder.SPAM, folder)
    }

    @Test
    fun contactNonSpam_goesToContacts() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = null,
            participants = listOf(Participant("+1", contactId = 9L)),
            messages = listOf(msg(Direction.IN, isSpam = false, ts = 2)),
        )
        assertEquals(Folder.CONTACTS, folder)
    }

    @Test
    fun unknownNonSpam_goesToInbox() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = null,
            participants = listOf(Participant("+1", contactId = null)),
            messages = listOf(msg(Direction.IN, isSpam = false, ts = 2)),
        )
        assertEquals(Folder.INBOX, folder)
    }

    @Test
    fun overrideBeatsSpam() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = Folder.CONTACTS,
            participants = listOf(Participant("+1", contactId = null)),
            messages = listOf(msg(Direction.IN, isSpam = true, ts = 2)),
        )
        assertEquals(Folder.CONTACTS, folder)
    }

    @Test
    fun latestInboundOnly_outboundDoesNotClearSpam() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = null,
            participants = emptyList(),
            messages = listOf(
                msg(Direction.IN, isSpam = true, ts = 1),
                msg(Direction.OUT, isSpam = false, ts = 2),
            ),
        )
        assertEquals(Folder.SPAM, folder)
    }

    @Test
    fun noInbound_contact_goesToContacts() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = null,
            participants = listOf(Participant("+1", contactId = 1L)),
            messages = listOf(msg(Direction.OUT, isSpam = false, ts = 1)),
        )
        assertEquals(Folder.CONTACTS, folder)
    }

    @Test
    fun notSpamOverride_prefersContacts() {
        assertEquals(
            Folder.CONTACTS,
            FolderRouter.notSpamOverride(listOf(Participant("a", contactId = 1))),
        )
        assertEquals(
            Folder.INBOX,
            FolderRouter.notSpamOverride(listOf(Participant("a", contactId = null))),
        )
    }

    @Test
    fun groupWithOneKnownContact_goesToContacts() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = null,
            participants = listOf(
                Participant("+12702173262", contactId = 42L, displayName = "Erin"),
                Participant("+15022656502", contactId = null),
            ),
            messages = listOf(msg(Direction.IN, isSpam = false, ts = 3)),
        )
        assertEquals(Folder.CONTACTS, folder)
    }

    @Test
    fun archiveOverride_sticks() {
        val folder = FolderRouter.recomputeThreadFolder(
            folderOverride = Folder.ARCHIVE,
            participants = listOf(Participant("+1", contactId = 9L)),
            messages = listOf(msg(Direction.IN, isSpam = true, ts = 2)),
        )
        assertEquals(Folder.ARCHIVE, folder)
    }
}
