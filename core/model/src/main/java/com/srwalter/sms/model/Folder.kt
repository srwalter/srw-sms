package com.srwalter.sms.model

/**
 * Conversation folders.
 *
 * Auto placement: Spam > Contacts > Inbox (PLAN.md KD-6).
 * [ARCHIVE] is user-only (sticky override), not assigned by auto rules.
 */
enum class Folder {
    SPAM,
    CONTACTS,
    INBOX,
    ARCHIVE,
}
