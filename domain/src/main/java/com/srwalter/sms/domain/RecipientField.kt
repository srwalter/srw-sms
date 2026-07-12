package com.srwalter.sms.domain

/**
 * Helpers for multi-recipient "To" fields (comma / semicolon / newline separated).
 * Autocomplete applies only to the incomplete last token.
 */
object RecipientField {
    private val separators = charArrayOf(',', ';', '\n', '\r')

    fun lastToken(raw: String): String {
        if (raw.isEmpty()) return ""
        val lastSep = raw.indexOfLast { it in separators }
        return if (lastSep < 0) raw.trim() else raw.substring(lastSep + 1).trim()
    }

    /**
     * Replace the incomplete last recipient with [replacement] (typically a phone number).
     * Preserves completed recipients and a trailing separator style of ", ".
     */
    fun replaceLastToken(raw: String, replacement: String): String {
        val cleaned = replacement.trim()
        if (raw.isEmpty()) return cleaned
        val lastSep = raw.indexOfLast { it in separators }
        return if (lastSep < 0) {
            cleaned
        } else {
            raw.substring(0, lastSep + 1).trimEnd() + " " + cleaned
        }
    }
}
