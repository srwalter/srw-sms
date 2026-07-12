package com.srwalter.sms.domain

/**
 * Parse SMS/RCS-style reaction messages (iMessage Tapback fallbacks + Google "Reacted … to …").
 *
 * When matched, the app attaches the emoji to the original bubble instead of showing
 * a standalone message row.
 *
 * Carrier/RCS fallbacks often wrap emoji and quoted text in format characters
 * (zero-width space U+200B, hair space U+200A, etc.). Those are stripped before match.
 */
object ReactionParser {

    data class ParsedReaction(
        val emoji: String,
        val targetBody: String,
    )

    /**
     * Invisible / padding characters common in RCS→SMS/MMS reaction fallbacks.
     * Keeps U+200D (ZWJ) so multi-codepoint emoji sequences stay intact.
     */
    private val STRIP_CHARS = Regex(
        "[\u200B\u200C\u200E\u200F\u2060\uFEFF\u00AD]", // ZWSP, ZWNJ, LTR/RTL marks, WJ, BOM, soft hyphen
    )
    /** Thin/hair/nbsp variants → ordinary space before collapse. */
    private val ODD_SPACE = Regex("[\u00A0\u2009\u200A\u202F\u205F]")

    private val QUOTE = """["“”'‘’]"""
    private val TAPBACK = Regex(
        """(?is)^\s*(Loved|Liked|Disliked|Laughed at|Emphasized|Questioned)\s+$QUOTE(.+?)$QUOTE\s*$""",
    )
    private val REACTED_TO = Regex(
        """(?is)^\s*Reacted\s+(.+?)\s+to\s+$QUOTE(.+?)$QUOTE\s*$""",
    )
    /**
     * `👍 to "…"` / `❤️ to "…"` (optional VS16, ZWJ sequences).
     * Token is validated by [looksLikeEmojiToken] so "Edited to …" is rejected.
     */
    private val EMOJI_TO = Regex(
        """(?is)^\s*(.+?)\s+to\s+$QUOTE(.+?)$QUOTE\s*$""",
    )

    private val TAPBACK_EMOJI = mapOf(
        "loved" to "❤️",
        "liked" to "👍",
        "disliked" to "👎",
        "laughed at" to "😂",
        "emphasized" to "‼️",
        "questioned" to "❓",
    )

    /**
     * Normalize body text for reaction parse and target matching.
     * Strips format chars carriers inject around emoji/quotes; collapses whitespace.
     */
    fun normalizeText(body: String): String {
        if (body.isEmpty()) return body
        return body
            .replace(STRIP_CHARS, "")
            .replace(ODD_SPACE, " ")
            .trim()
            .replace(Regex("\\s+"), " ")
    }

    fun parse(body: String): ParsedReaction? {
        val text = normalizeText(body)
        if (text.isEmpty()) return null

        TAPBACK.matchEntire(text)?.let { m ->
            val kind = m.groupValues[1].lowercase()
            val target = normalizeText(m.groupValues[2])
            val emoji = TAPBACK_EMOJI[kind] ?: return null
            if (target.isEmpty()) return null
            return ParsedReaction(emoji = emoji, targetBody = target)
        }

        REACTED_TO.matchEntire(text)?.let { m ->
            val emoji = normalizeText(m.groupValues[1])
            val target = normalizeText(m.groupValues[2])
            if (emoji.isEmpty() || target.isEmpty()) return null
            // Reject if "emoji" looks like a long English phrase
            if (emoji.length > 16 && emoji.all { it.isLetter() || it.isWhitespace() }) return null
            return ParsedReaction(emoji = emoji, targetBody = target)
        }

        EMOJI_TO.matchEntire(text)?.let { m ->
            val emoji = normalizeText(m.groupValues[1])
            val target = normalizeText(m.groupValues[2])
            if (emoji.isEmpty() || target.isEmpty()) return null
            if (!looksLikeEmojiToken(emoji)) return null
            return ParsedReaction(emoji = emoji, targetBody = target)
        }

        return null
    }

    /**
     * Accept short emoji / pictograph tokens; reject English phrases like "Edited".
     */
    private fun looksLikeEmojiToken(token: String): Boolean {
        if (token.length > 24) return false
        if (token.all { it.isLetter() || it.isWhitespace() }) return false
        val first = token.first()
        // Latin-letter lead-in ⇒ not an emoji reaction glyph
        if (first.isLetter() && first.code < 0x0300) return false
        return true
    }
}
