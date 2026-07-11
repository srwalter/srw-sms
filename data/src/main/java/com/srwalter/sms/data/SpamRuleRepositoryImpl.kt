package com.srwalter.sms.data

import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.SaveRuleResult
import com.srwalter.sms.domain.ports.SpamRuleRepository
import com.srwalter.sms.model.SpamRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SpamRuleRepositoryImpl(
    private val db: SrwSmsDatabase,
) : SpamRuleRepository {

    private val dao = db.spamRuleDao()

    override fun observeRules(): Flow<List<SpamRule>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    override suspend fun getEnabledRulesOrdered(): List<SpamRule> =
        dao.enabledOrdered().map { it.toModel() }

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
