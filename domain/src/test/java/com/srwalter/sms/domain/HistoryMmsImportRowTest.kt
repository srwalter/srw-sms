package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.HistoryMmsImportRow
import com.srwalter.sms.model.AttachmentDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PR16: MMS history import row contract.
 */
class HistoryMmsImportRowTest {

    @Test
    fun buildsImportRowWithParts() {
        val row = HistoryMmsImportRow(
            providerMmsId = 42L,
            address = "+15551212",
            senderAddress = "+15551212",
            body = "hi",
            subject = "sub",
            timestamp = 1_700_000_000_000L,
            isInbound = true,
            providerThreadId = 9L,
            subscriptionId = 1,
            read = false,
            idempotencyKey = "k",
            attachments = listOf(
                AttachmentDraft(0, "image/jpeg", "a.jpg", "/files/mms/import_42/0_a.jpg", 100),
            ),
            recipients = listOf("+15551212", "+15553434"),
        )
        assertEquals(42L, row.providerMmsId)
        assertTrue(row.isInbound)
        assertEquals(1, row.attachments.size)
        assertTrue(row.attachments.first().localPath.contains("import_42"))
        assertEquals(2, row.recipients.size)
    }

    @Test
    fun importIdempotencyMaterialIsStable() {
        val key = Idempotency.sha256Hex(
            listOf("mms-import", "42", "+15551212", "1700000000000").joinToString("|"),
        )
        val key2 = Idempotency.sha256Hex(
            listOf("mms-import", "42", "+15551212", "1700000000000").joinToString("|"),
        )
        assertEquals(key, key2)
        assertEquals(64, key.length)
    }
}
