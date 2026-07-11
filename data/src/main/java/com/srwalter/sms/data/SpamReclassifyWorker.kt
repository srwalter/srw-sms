package com.srwalter.sms.data

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.FolderRouter
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder

/**
 * Bulk reclassify existing inbound messages after spam rules change (PR10).
 */
class SpamReclassifyHelper(
    private val db: SrwSmsDatabase,
    private val classifier: SpamClassifier,
) {
    suspend fun reclassifyAll(): Int {
        val rules = db.spamRuleDao().enabledOrdered().map { entity -> entity.toModel() }
        classifier.replaceRules(rules)
        val allThreads = db.threadDao().getAll()
        var updated = 0
        for (t in allThreads) {
            val msgs = db.messageDao().listForThread(t.id)
            var dirty = false
            for (m in msgs) {
                if (m.direction != Direction.IN.name) continue
                val match = classifier.classify(m.sender_address, m.body)
                val isSpam = match != null
                val ruleId = match?.ruleId
                if (m.is_spam != isSpam || m.spam_matched_rule_id != ruleId) {
                    db.messageDao().update(
                        m.copy(is_spam = isSpam, spam_matched_rule_id = ruleId),
                    )
                    dirty = true
                    updated++
                }
            }
            if (dirty) {
                val parts = db.participantDao().forThread(t.id).map { p -> p.toModel() }
                val messageModels = db.messageDao().listForThread(t.id).map { msg -> msg.toModel() }
                val override = t.folder_override?.let { Folder.valueOf(it) }
                val folder = FolderRouter.recomputeThreadFolder(override, parts, messageModels)
                db.threadDao().update(t.copy(folder = folder.name))
            }
        }
        return updated
    }
}

class SpamReclassifyWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val deps = ReclassifyDepsHolder.deps ?: return Result.retry()
        return try {
            val n = deps.helper.reclassifyAll()
            Log.i(TAG, "reclassified $n messages")
            Result.success()
        } catch (t: Throwable) {
            Log.e(TAG, "reclassify failed", t)
            Result.retry()
        }
    }

    companion object {
        private const val TAG = "SpamReclassify"
        const val UNIQUE = "spam_reclassify"

        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SpamReclassifyWorker>().build(),
            )
        }
    }
}

data class ReclassifyDeps(val helper: SpamReclassifyHelper)

object ReclassifyDepsHolder {
    @Volatile
    var deps: ReclassifyDeps? = null
}
