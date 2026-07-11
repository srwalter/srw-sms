package com.srwalter.sms.domain

import com.srwalter.sms.common.FakeElapsedClock
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.SpamRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpamClassifierTest {

    private fun rule(
        id: Long,
        pattern: String,
        target: MatchTarget = MatchTarget.BODY,
        enabled: Boolean = true,
        order: Int = id.toInt(),
    ) = SpamRule(
        id = id,
        name = "r$id",
        pattern = pattern,
        target = target,
        enabled = enabled,
        orderIndex = order,
        caseInsensitive = true,
    )

    @Test
    fun matchesBody() {
        val c = SpamClassifier()
        c.replaceRules(listOf(rule(1, "free.?money")))
        val m = c.classify("555", "Get FREE money now")
        assertNotNull(m)
        assertEquals(1L, m!!.ruleId)
    }

    @Test
    fun bothIsOr() {
        val c = SpamClassifier()
        c.replaceRules(listOf(rule(1, "badcorp", MatchTarget.BOTH)))
        assertNotNull(c.classify("badcorp", "hello"))
        assertNotNull(c.classify("555", "visit badcorp"))
        assertNull(c.classify("555", "hello"))
    }

    @Test
    fun senderOnly() {
        val c = SpamClassifier()
        c.replaceRules(listOf(rule(1, "^12345$", MatchTarget.SENDER)))
        assertNotNull(c.classify("12345", "hi"))
        assertNull(c.classify("99999", "12345 in body"))
    }

    @Test
    fun disabledSkipped() {
        val c = SpamClassifier()
        c.replaceRules(listOf(rule(1, "spam", enabled = false)))
        assertNull(c.classify("x", "spam here"))
    }

    @Test
    fun orderMatters() {
        val c = SpamClassifier()
        c.replaceRules(
            listOf(
                rule(2, "offer", order = 2),
                rule(1, "offer", order = 1),
            ),
        )
        assertEquals(1L, c.classify("x", "special offer")!!.ruleId)
    }

    @Test
    fun validateEmpty() {
        assertEquals("Pattern required", SpamClassifier.validate(""))
        assertEquals("Pattern required", SpamClassifier.validate("   "))
    }

    @Test
    fun validateInvalid() {
        val err = SpamClassifier.validate("(")
        assertNotNull(err)
    }

    @Test
    fun budgetFailOpen() {
        val clock = FakeElapsedClock(0)
        val c = SpamClassifier(clock = clock, budgetMs = 10)
        c.replaceRules(listOf(rule(1, "a")))
        // Force clock past budget before match evaluation completes path
        clock.set(100)
        // First call: start=100, then advance won't happen mid-loop without our help.
        // Use a classifier that advances clock each elapsed call via custom clock.
        val advancing = object : com.srwalter.sms.common.ElapsedClock {
            var t = 0L
            override fun elapsedMillis(): Long {
                val cur = t
                t += 50
                return cur
            }
        }
        val c2 = SpamClassifier(clock = advancing, budgetMs = 40)
        c2.replaceRules((1..5).map { rule(it.toLong(), "nomatch$it") })
        assertNull(c2.classify("s", "body"))
        assertTrue(c2.budgetExceededCount.get() >= 1)
    }

    @Test
    fun maxRulesCap() {
        val c = SpamClassifier(maxRules = 2)
        c.replaceRules((1..5).map { rule(it.toLong(), "zzz$it") })
        // none match; still evaluate only 2
        assertNull(c.classify("s", "body"))
    }

    @Test
    fun re2HandlesNestedQuantifiersQuickly() {
        val c = SpamClassifier()
        // Pathological for Java regex; RE2 should still finish
        c.replaceRules(listOf(rule(1, "(a+)+$")))
        val start = System.nanoTime()
        val result = c.classify("x", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaa!")
        val ms = (System.nanoTime() - start) / 1_000_000
        assertNull(result)
        assertTrue("RE2 should finish quickly, took ${ms}ms", ms < 500)
    }
}
