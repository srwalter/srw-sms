package com.srwalter.sms.domain

import com.google.re2j.Pattern
import com.google.re2j.PatternSyntaxException
import com.srwalter.sms.common.ElapsedClock
import com.srwalter.sms.common.SystemElapsedClock
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.SpamMatch
import com.srwalter.sms.model.SpamRule
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class CompiledRule(
    val rule: SpamRule,
    val pattern: Pattern,
)

/**
 * RE2-based spam classifier with fail-open budget (KD-7, KD-19).
 *
 * - Max 32 rules evaluated per message
 * - Max 100ms wall budget (elapsed clock)
 * - BOTH = OR (sender OR body)
 * - Inbound-only (caller responsibility)
 */
class SpamClassifier(
    private val clock: ElapsedClock = SystemElapsedClock,
    private val maxRules: Int = 32,
    private val budgetMs: Long = 100L,
    private val bodyCap: Int = 10_000,
    private val senderCap: Int = 256,
) {
    private val ruleCache = AtomicReference<List<CompiledRule>>(emptyList())
    val budgetExceededCount = AtomicInteger(0)

    fun replaceRules(rules: List<SpamRule>) {
        val compiled = rules
            .filter { it.enabled }
            .sortedBy { it.orderIndex }
            .mapNotNull { rule ->
                try {
                    CompiledRule(rule, compile(rule.pattern, rule.caseInsensitive))
                } catch (_: PatternSyntaxException) {
                    null
                }
            }
        ruleCache.set(compiled)
    }

    fun classify(sender: String, body: String): SpamMatch? {
        val start = clock.elapsedMillis()
        val bodyCapped = body.take(bodyCap)
        val senderCapped = sender.take(senderCap)
        var evaluated = 0
        for (cr in ruleCache.get()) {
            if (evaluated >= maxRules) {
                budgetExceededCount.incrementAndGet()
                return null
            }
            if (clock.elapsedMillis() - start > budgetMs) {
                budgetExceededCount.incrementAndGet()
                return null
            }
            evaluated++
            val senderHit = cr.rule.target != MatchTarget.BODY &&
                cr.pattern.matcher(senderCapped).find()
            val bodyHit = cr.rule.target != MatchTarget.SENDER &&
                cr.pattern.matcher(bodyCapped).find()
            if (senderHit || bodyHit) {
                return SpamMatch(cr.rule.id, cr.rule.name)
            }
        }
        return null
    }

    companion object {
        const val MAX_PATTERN_LENGTH = 512

        fun compile(pattern: String, caseInsensitive: Boolean): Pattern {
            val flags = if (caseInsensitive) Pattern.CASE_INSENSITIVE else 0
            return Pattern.compile(pattern, flags)
        }

        fun validate(pattern: String): String? {
            if (pattern.isBlank()) return "Pattern required"
            if (pattern.length > MAX_PATTERN_LENGTH) {
                return "Pattern exceeds $MAX_PATTERN_LENGTH characters"
            }
            return try {
                compile(pattern, caseInsensitive = true)
                null
            } catch (e: PatternSyntaxException) {
                e.description ?: "Invalid RE2 pattern"
            }
        }
    }
}
