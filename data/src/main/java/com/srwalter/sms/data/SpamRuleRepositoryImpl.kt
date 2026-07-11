package com.srwalter.sms.data

import com.srwalter.sms.data.db.AppMetaEntity
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.SaveRuleResult
import com.srwalter.sms.domain.ports.SpamRuleRepository
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.SpamRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SpamRuleRepositoryImpl(
    private val db: SrwSmsDatabase,
) : SpamRuleRepository {

    private val dao = db.spamRuleDao()
    private val meta = db.appMetaDao()
    private val seedMutex = Mutex()

    private suspend fun ensureDefaultRules() {
        seedMutex.withLock {
            val version = meta.get(META_SEED_VERSION)?.toIntOrNull() ?: 0
            val existing = dao.allOrdered()
            val existingPatterns = existing.map { it.pattern.lowercase() }.toSet()

            // Insert any missing built-in patterns (works for fresh install and upgrades).
            var added = 0
            defaultRules(System.currentTimeMillis()).forEach { rule ->
                if (rule.pattern.lowercase() !in existingPatterns) {
                    dao.insert(rule.toEntity().copy(id = 0))
                    added++
                }
            }

            if (version < SEED_VERSION || added > 0) {
                meta.put(AppMetaEntity(META_SEED_VERSION, SEED_VERSION.toString()))
            }
        }
    }

    override fun observeRules(): Flow<List<SpamRule>> =
        dao.observeAll()
            .onStart { ensureDefaultRules() }
            .map { list -> list.map { it.toModel() } }

    override suspend fun getEnabledRulesOrdered(): List<SpamRule> {
        ensureDefaultRules()
        return dao.enabledOrdered().map { it.toModel() }
    }

    override suspend fun save(rule: SpamRule): SaveRuleResult {
        val error = SpamClassifier.validate(rule.pattern)
        if (error != null) return SaveRuleResult.Error(error)
        val entity = rule.toEntity().let {
            if (it.created_at == 0L) it.copy(created_at = System.currentTimeMillis()) else it
        }
        val saved = if (entity.id == 0L) {
            val newId = dao.insert(entity.copy(id = 0))
            dao.allOrdered().firstOrNull { it.id == newId }
                ?: dao.allOrdered().lastOrNull { it.pattern == rule.pattern && it.name == rule.name }
        } else {
            dao.upsert(entity)
            dao.allOrdered().firstOrNull { it.id == entity.id }
        } ?: return SaveRuleResult.Error("Failed to save rule")
        return SaveRuleResult.Ok(saved.toModel())
    }

    override suspend fun delete(ruleId: Long) {
        dao.delete(ruleId)
    }

    override suspend fun reorder(ids: List<Long>) {
        ids.forEachIndexed { index, id -> dao.setOrder(id, index) }
    }

    companion object {
/** Bump when built-in default patterns change so missing ones are inserted. */
        const val SEED_VERSION = 4
        const val META_SEED_VERSION = "spam_rules_seed_version"

        fun defaultRules(now: Long = System.currentTimeMillis()): List<SpamRule> = listOf(
            SpamRule(
                name = "Stop to stop",
                pattern = "stop to stop",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 0,
                caseInsensitive = true,
                createdAt = now,
            ),
            SpamRule(
                name = "Stop to end",
                pattern = "stop to end",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 1,
                caseInsensitive = true,
                createdAt = now,
            ),
            SpamRule(
                name = "Stop2end",
                pattern = "stop2end",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 2,
                caseInsensitive = true,
                createdAt = now,
            ),
            SpamRule(
                name = "Stoptoend",
                pattern = "stoptoend",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 3,
                caseInsensitive = true,
                createdAt = now,
            ),
            SpamRule(
                name = "Stop to opt",
                pattern = "stop to opt",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 4,
                caseInsensitive = true,
                createdAt = now,
            ),
            SpamRule(
                name = "Stop=end",
                pattern = "stop=end",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 5,
                caseInsensitive = true,
                createdAt = now,
            ),
        )
    }
}
