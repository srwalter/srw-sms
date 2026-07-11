package com.srwalter.sms.data

import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.SaveRuleResult
import com.srwalter.sms.domain.ports.SpamRuleRepository
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.SpamRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

class SpamRuleRepositoryImpl(
    private val db: SrwSmsDatabase,
) : SpamRuleRepository {

    private val dao = db.spamRuleDao()
    private var seeded = false

    private suspend fun ensureExampleRules() {
        if (seeded) return
        seeded = true
        if (dao.allOrdered().isNotEmpty()) return
val now = System.currentTimeMillis()
        // Default spam patterns (marketing opt-out phrases common in SMS)
        listOf(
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
                name = "Stop to opt",
                pattern = "stop to opt",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 3,
                caseInsensitive = true,
                createdAt = now,
            ),
            SpamRule(
                name = "Stop=end",
                pattern = "stop=end",
                target = MatchTarget.BODY,
                enabled = true,
                orderIndex = 4,
                caseInsensitive = true,
                createdAt = now,
            ),
        ).forEach { dao.upsert(it.toEntity().copy(id = 0)) }
    }

    override fun observeRules(): Flow<List<SpamRule>> =
        dao.observeAll()
            .onStart { ensureExampleRules() }
            .map { list -> list.map { it.toModel() } }

    override suspend fun getEnabledRulesOrdered(): List<SpamRule> {
        ensureExampleRules()
        return dao.enabledOrdered().map { it.toModel() }
    }

    override suspend fun save(rule: SpamRule): SaveRuleResult {
        val error = SpamClassifier.validate(rule.pattern)
        if (error != null) return SaveRuleResult.Error(error)
        val entity = rule.toEntity().let {
            if (it.created_at == 0L) it.copy(created_at = System.currentTimeMillis()) else it
        }
        val id = if (entity.id == 0L) {
            dao.upsert(entity.copy(id = 0))
        } else {
            dao.upsert(entity)
            entity.id
        }
        // Room REPLACE with id=0 may not return generated id correctly on all versions;
        // re-read by pattern+name if needed.
        val saved = dao.allOrdered().firstOrNull { it.id == id }
            ?: dao.allOrdered().lastOrNull { it.pattern == rule.pattern && it.name == rule.name }
            ?: return SaveRuleResult.Error("Failed to save rule")
        return SaveRuleResult.Ok(saved.toModel())
    }

    override suspend fun delete(ruleId: Long) {
        dao.delete(ruleId)
    }

    override suspend fun reorder(ids: List<Long>) {
        ids.forEachIndexed { index, id -> dao.setOrder(id, index) }
    }
}
