package com.srwalter.sms.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReactionParserTest {

    @Test
    fun parsesIosTapbacks() {
        val p = ReactionParser.parse("Liked “hello world”")!!
        assertEquals("👍", p.emoji)
        assertEquals("hello world", p.targetBody)

        assertEquals("❤️", ReactionParser.parse("Loved \"thanks\"")!!.emoji)
        assertEquals("😂", ReactionParser.parse("Laughed at “joke”")!!.emoji)
        assertEquals("❓", ReactionParser.parse("Questioned “really?”")!!.emoji)
    }

    @Test
    fun parsesGoogleReactedTo() {
        val p = ReactionParser.parse("Reacted 👍 to \"see you soon\"")!!
        assertEquals("👍", p.emoji)
        assertEquals("see you soon", p.targetBody)

        val heart = ReactionParser.parse("Reacted ❤️ to “ok”")!!
        assertEquals("❤️", heart.emoji)
        assertEquals("ok", heart.targetBody)
    }

    @Test
    fun parsesEmojiToForm() {
        val p = ReactionParser.parse("🔥 to \"nice\"")!!
        assertEquals("🔥", p.emoji)
        assertEquals("nice", p.targetBody)
    }

    @Test
    fun rejectsNormalMessages() {
        assertNull(ReactionParser.parse("hello world"))
        assertNull(ReactionParser.parse("I liked that movie"))
        assertNull(ReactionParser.parse(""))
    }
}
