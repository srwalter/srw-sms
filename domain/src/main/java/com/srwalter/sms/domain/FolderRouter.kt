package com.srwalter.sms.domain

import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.Participant

/**
 * Normative thread folder algorithm (PLAN.md KD-6).
 *
 * folderOverride ?? (latestInbound.isSpam ? SPAM : hasKnownContact ? CONTACTS : INBOX)
 */
object FolderRouter {

    fun recomputeThreadFolder(
        folderOverride: Folder?,
        participants: List<Participant>,
        messages: List<Message>,
    ): Folder {
        folderOverride?.let { return it }

        val latestInbound = messages
            .filter { it.direction == Direction.IN }
            .maxByOrNull { it.timestamp }

        val spam = latestInbound?.isSpam == true
        val hasKnownContact = participants.any { it.contactId != null }

        return when {
            spam -> Folder.SPAM
            hasKnownContact -> Folder.CONTACTS
            else -> Folder.INBOX
        }
    }

    /**
     * "Not spam" sticky override: CONTACTS if any known contact, else INBOX.
     */
    fun notSpamOverride(participants: List<Participant>): Folder =
        if (participants.any { it.contactId != null }) Folder.CONTACTS else Folder.INBOX
}
