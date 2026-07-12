package com.srwalter.sms.domain

import com.srwalter.sms.model.AttachmentDraft
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsSizeLimitsTest {

    @Test
    fun requiresMmsForAttachmentsOrMultipleRecipients() {
        assertFalse(MmsSizeLimits.requiresMms(listOf("+15551212"), emptyList()))
        assertTrue(
            MmsSizeLimits.requiresMms(
                listOf("+15551212"),
                listOf(AttachmentDraft(0, "image/jpeg", "a.jpg", "/a", 100)),
            ),
        )
        assertTrue(MmsSizeLimits.requiresMms(listOf("+1", "+2"), emptyList()))
    }

    @Test
    fun rejectsOversizeTotal() {
        val big = AttachmentDraft(0, "image/jpeg", "big.jpg", "/b", MmsSizeLimits.MAX_TOTAL_BYTES + 1L)
        val r = MmsSizeLimits.check(listOf(big))
        assertFalse(r.ok)
        assertTrue(r.reason!!.startsWith("part_too_large") || r.reason!!.startsWith("total_too_large"))
    }

    @Test
    fun acceptsUnderLimit() {
        val a = AttachmentDraft(0, "image/jpeg", "a.jpg", "/a", 100_000)
        val r = MmsSizeLimits.check(listOf(a), bodyBytes = 50)
        assertTrue(r.ok)
        assertTrue(r.totalBytes == 100_050L)
    }
}
