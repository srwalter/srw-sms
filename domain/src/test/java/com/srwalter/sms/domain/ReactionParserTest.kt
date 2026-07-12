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

        val heart = ReactionParser.parse("❤️ to \"ok\"")!!
        assertEquals("❤️", heart.emoji)
        assertEquals("ok", heart.targetBody)
    }

    @Test
    fun parsesCarrierWrappedEmojiToWithZwspAndHairSpace() {
        // Real group MMS fallback (N312F): ZWSP around heart, hair spaces inside quotes
        val body =
            "\u200B❤️\u200B to “\u200AComing up on 500 miles self drive for the day\u200A”"
        val p = ReactionParser.parse(body)!!
        assertEquals("❤️", p.emoji)
        assertEquals("Coming up on 500 miles self drive for the day", p.targetBody)
    }

    @Test
    fun parsesThumbsUpWithLeadingHairSpace() {
        val body = "\u200A\u200B👍\u200B to “\u200AThanks!\u200A”\u200A"
        val p = ReactionParser.parse(body)!!
        assertEquals("👍", p.emoji)
        assertEquals("Thanks!", p.targetBody)
    }

    @Test
    fun rejectsEditedToAsReaction() {
        assertNull(ReactionParser.parse("Edited to “So I have put 700 miles on the Tesla”"))
    }

    @Test
    fun rejectsNormalMessages() {
        assertNull(ReactionParser.parse("hello world"))
        assertNull(ReactionParser.parse("I liked that movie"))
        assertNull(ReactionParser.parse(""))
    }
}
