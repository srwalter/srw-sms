package com.srwalter.sms.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class RecipientFieldTest {

    @Test
    fun lastToken_singleRecipient() {
        assertEquals("Alice", RecipientField.lastToken("Alice"))
        assertEquals("555", RecipientField.lastToken("  555  "))
        assertEquals("", RecipientField.lastToken(""))
    }

    @Test
    fun lastToken_afterComma() {
        assertEquals("Bob", RecipientField.lastToken("Alice, Bob"))
        assertEquals("Bo", RecipientField.lastToken("+1555, Bo"))
        assertEquals("", RecipientField.lastToken("Alice,"))
        assertEquals("9", RecipientField.lastToken("Alice;9"))
    }

    @Test
    fun replaceLastToken_single() {
        assertEquals("+15551212", RecipientField.replaceLastToken("Ali", "+15551212"))
        assertEquals("+1", RecipientField.replaceLastToken("", "+1"))
    }

    @Test
    fun replaceLastToken_preservesPriorRecipients() {
        assertEquals(
            "Alice, +15559876",
            RecipientField.replaceLastToken("Alice, Bo", "+15559876"),
        )
        assertEquals(
            "+1; +2",
            RecipientField.replaceLastToken("+1; x", "+2"),
        )
    }
}
