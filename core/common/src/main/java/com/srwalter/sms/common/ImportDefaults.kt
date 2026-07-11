package com.srwalter.sms.common

/**
 * User-controlled SMS history import limits.
 * Default is [DEFAULT_MESSAGE_LIMIT] most recent messages (newest first).
 */
object ImportDefaults {
    const val DEFAULT_MESSAGE_LIMIT: Int = 500

    /** Presets offered in the import dialog; null means all messages. */
    val MESSAGE_LIMIT_PRESETS: List<Int?> = listOf(100, DEFAULT_MESSAGE_LIMIT, 2000, null)

    fun label(limit: Int?): String = when (limit) {
        null -> "All messages"
        else -> "Last $limit messages"
    }
}
