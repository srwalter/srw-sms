package com.srwalter.sms.domain

/**
 * Parse SMS/RCS-style reaction messages (iMessage Tapback fallbacks + Google "Reacted … to …").
 *
 * When matched, the app attaches the emoji to the original bubble instead of showing
 * a standalone message row.
 */
object ReactionParser {

    data class ParsedReaction(
        val emoji: String,
        val targetBody: String,
    )

    private val QUOTE = """["“”'‘’]"""
    private val TAPBACK = Regex(
        """(?is)^\s*(Loved|Liked|Disliked|Laughed at|Emphasized|Questioned)\s+$QUOTE(.+?)$QUOTE\s*$""",
    )
    private val REACTED_TO = Regex(
        """(?is)^\s*Reacted\s+(.+?)\s+to\s+$QUOTE(.+?)$QUOTE\s*$""",
    )
    private val EMOJI_TO = Regex(
        """(?is)^\s*(\p{So}|\p{Sk}|[\u2600-\u27BF]|[\uD83C-\uDBFF\uDC00-\uDFFF]+)\s+to\s+$QUOTE(.+?)$QUOTE\s*$""",
    )

    private val TAPBACK_EMOJI = mapOf(
        "loved" to "❤️",
        "liked" to "👍",
        "disliked" to "👎",
        "laughed at" to "😂",
        "emphasized" to "‼️",
        "questioned" to "❓",
    )

    fun parse(body: String): ParsedReaction? {
        val text = body.trim()
        if (text.isEmpty()) return null

        TAPBACK.matchEntire(text)?.let { m ->
            val kind = m.groupValues[1].lowercase()
            val target = m.groupValues[2].trim()
            val emoji = TAPBACK_EMOJI[kind] ?: return null
            if (target.isEmpty()) return null
            return ParsedReaction(emoji = emoji, targetBody = target)
        }

        REACTED_TO.matchEntire(text)?.let { m ->
            val emoji = m.groupValues[1].trim()
            val target = m.groupValues[2].trim()
            if (emoji.isEmpty() || target.isEmpty()) return null
            // Reject if "emoji" looks like a long English phrase
            if (emoji.length > 16 && emoji.all { it.isLetter() || it.isWhitespace() }) return null
            return ParsedReaction(emoji = emoji, targetBody = target)
        }

        EMOJI_TO.matchEntire(text)?.let { m ->
            val emoji = m.groupValues[1].trim()
            val target = m.groupValues[2].trim()
            if (emoji.isEmpty() || target.isEmpty()) return null
            return ParsedReaction(emoji = emoji, targetBody = target)
        }

        return null
    }
}
