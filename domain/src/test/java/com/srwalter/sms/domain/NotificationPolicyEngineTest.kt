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
        val d = engine.decide(
            folder = Folder.CONTACTS,
            threadId = 1,
            mutedUntilEpochMillis = null,
            snoozedUntilEpochMillis = null,
            nowWallClockMillis = 0,
        )
        assertTrue(d.showAlert)
        assertEquals("no_rate_limit", d.reason)
    }

    @Test
    fun inboxRateLimitedAfterFirst() = runBlocking {
        val clock = FakeElapsedClock(0)
        val store = InMemoryRateLimitStore()
        val engine = NotificationPolicyEngine(store, clock)
        val first = engine.decide(Folder.INBOX, 1, null, null, 0)
        assertTrue(first.showAlert)
        clock.advance(1_000)
        val second = engine.decide(Folder.INBOX, 2, null, null, 0)
        assertFalse(second.showAlert)
        assertTrue(second.updateSummary)
        assertEquals("rate_limited", second.reason)
        clock.advance(NotificationPolicyEngine.SIX_HOURS_MS)
        val third = engine.decide(Folder.INBOX, 3, null, null, 0)
        assertTrue(third.showAlert)
    }

    @Test
    fun spamDisabledByDefault() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        val d = engine.decide(Folder.SPAM, 1, null, null, 0)
        assertFalse(d.showAlert)
        assertEquals("folder_disabled", d.reason)
    }

    @Test
    fun updateFolderEnablesSpam() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        engine.updateFolder(
            engine.configFor(Folder.SPAM).copy(enabled = true, importance = NotificationImportance.LOW),
        )
        val d = engine.decide(Folder.SPAM, 1, null, null, 0)
        assertTrue(d.showAlert)
    }

    @Test
    fun muteSuppresses() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        val d = engine.decide(
            folder = Folder.CONTACTS,
            threadId = 1,
            mutedUntilEpochMillis = 10_000,
            snoozedUntilEpochMillis = null,
            nowWallClockMillis = 5_000,
        )
        assertFalse(d.showAlert)
        assertEquals("thread_muted", d.reason)
    }

    @Test
    fun customIntervalApplies() = runBlocking {
        val clock = FakeElapsedClock(0)
        val store = InMemoryRateLimitStore()
        val engine = NotificationPolicyEngine(store, clock)
        engine.updateFolder(
            engine.configFor(Folder.INBOX).copy(minIntervalMs = NotificationPolicyEngine.ONE_HOUR_MS),
        )
        assertTrue(engine.decide(Folder.INBOX, 1, null, null, 0).showAlert)
        clock.advance(30 * 60 * 1000L)
        assertFalse(engine.decide(Folder.INBOX, 2, null, null, 0).showAlert)
        clock.advance(30 * 60 * 1000L)
        assertTrue(engine.decide(Folder.INBOX, 3, null, null, 0).showAlert)
    }

    @Test
    fun snoozeDefersLikeRateLimit() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        // While snoozed: deferred (goes into pending queue via SystemNotifier enqueue path)
        val duringSnooze = engine.decide(
            folder = Folder.CONTACTS,
            threadId = 1,
            mutedUntilEpochMillis = null,
            snoozedUntilEpochMillis = 50_000,
            nowWallClockMillis = 10_000,
        )
        assertFalse(duringSnooze.showAlert)
        assertEquals("snoozed", duringSnooze.reason)

        // After snooze expires: allowed through
        val afterSnooze = engine.decide(
            folder = Folder.CONTACTS,
            threadId = 1,
            mutedUntilEpochMillis = null,
            snoozedUntilEpochMillis = 50_000,
            nowWallClockMillis = 60_000,
        )
        assertTrue(afterSnooze.showAlert)
    }

    @Test
    fun snoozeDoesNotFireSummaryWhenDisabled() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        // Contacts has summaryOnSuppress=false by default
        val d = engine.decide(
            folder = Folder.CONTACTS,
            threadId = 1,
            mutedUntilEpochMillis = null,
            snoozedUntilEpochMillis = 999_999,
            nowWallClockMillis = 0,
        )
        assertFalse(d.showAlert)
        assertFalse(d.updateSummary) // contacts default: no summary on suppress
    }

    @Test
    fun snoozeFiresSummaryWhenEnabled() = runBlocking {
        val engine = NotificationPolicyEngine(InMemoryRateLimitStore(), FakeElapsedClock())
        // Inbox has summaryOnSuppress=true by default
        val d = engine.decide(
            folder = Folder.INBOX,
            threadId = 1,
            mutedUntilEpochMillis = null,
            snoozedUntilEpochMillis = 999_999,
            nowWallClockMillis = 0,
        )
        assertFalse(d.showAlert)
        assertTrue(d.updateSummary) // inbox default: show summary on suppress
    }
}
