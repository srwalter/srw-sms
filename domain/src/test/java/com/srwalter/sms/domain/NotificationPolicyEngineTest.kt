package com.srwalter.sms.domain

import com.srwalter.sms.common.FakeElapsedClock
import com.srwalter.sms.model.Folder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPolicyEngineTest {

    @Test
    fun contactsAlwaysAlertWhenEnabled() = runBlocking {
        val clock = FakeElapsedClock(1_000)
        val store = InMemoryRateLimitStore()
        val engine = NotificationPolicyEngine(store, clock)
        val d = engine.decide(Folder.CONTACTS, threadId = 1, mutedUntilEpochMillis = null, nowWallClockMillis = 0)
        assertTrue(d.showAlert)
        assertEquals("no_rate_limit", d.reason)
    }

    @Test
    fun inboxRateLimitedAfterFirst() = runBlocking {
        val clock = FakeElapsedClock(0)
        val store = InMemoryRateLimitStore()
        val engine = NotificationPolicyEngine(store, clock)
        val first = engine.decide(Folder.INBOX, 1, null, 0)
        assertTrue(first.showAlert)
        clock.advance(1_000)
        val second = engine.decide(Folder.INBOX, 2, null, 0)
        assertFalse(second.showAlert)
        assertTrue(second.updateSummary)
        assertEquals("rate_limited", second.reason)
        clock.advance(NotificationPolicyEngine.SIX_HOURS_MS)
        val third = engine.decide(Folder.INBOX, 3, null, 0)
        assertTrue(third.showAlert)
    }

    @Test
    fun spamDisabled() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        val d = engine.decide(Folder.SPAM, 1, null, 0)
        assertFalse(d.showAlert)
        assertEquals("folder_disabled", d.reason)
    }

    @Test
    fun muteSuppresses() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        val d = engine.decide(
            Folder.CONTACTS,
            threadId = 1,
            mutedUntilEpochMillis = 10_000,
            nowWallClockMillis = 5_000,
        )
        assertFalse(d.showAlert)
        assertEquals("thread_muted", d.reason)
    }
}
