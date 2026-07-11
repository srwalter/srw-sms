package com.srwalter.sms.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNormalizeTest {

    @Test
    fun nationalAndE164_sameKey() {
        val a = PhoneNormalize.normalize("5022656502")
        val b = PhoneNormalize.normalize("+15022656502")
        val c = PhoneNormalize.normalize("1-502-265-6502")
        val d = PhoneNormalize.normalize("(502) 265-6502")
        assertEquals("+15022656502", a)
        assertEquals(a, b)
        assertEquals(a, c)
        assertEquals(a, d)
        assertTrue(PhoneNormalize.sameAddress("5022656502", "+15022656502"))
    }

    @Test
    fun addressKey_dedupesVariants() {
        val key = PhoneNormalize.normalizedAddressKey(
            listOf("5022656502", "+15022656502", "15022656502"),
        )
        assertEquals("+15022656502", key)
    }

    @Test
    fun shortCode_unchanged() {
        assertEquals("12345", PhoneNormalize.normalize("12345"))
        assertEquals("88022", PhoneNormalize.normalize("88022"))
    }

    @Test
    fun alphanumeric_unchanged() {
        assertEquals("AMAZON", PhoneNormalize.normalize("AMAZON"))
        assertEquals("Verify", PhoneNormalize.normalize("Verify"))
    }

    @Test
    fun alreadyE164_international() {
        assertEquals("+447911123456", PhoneNormalize.normalize("+44 7911 123456"))
    }
}
