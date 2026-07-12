package com.srwalter.sms.data

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters

/**
 * Dual-write reconcile + orphan media GC (PR16).
 * - Retry pending provider deletes
 * - GC unreferenced files under files/mms/
 */
class ReconcileWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val deps = ReconcileDepsHolder.deps ?: return Result.retry()
        return try {
            val deleted = processPendingDeletes(deps)
            val orphans = MmsOrphanGc.run(applicationContext, deps.messageRepository)
            Log.i(TAG, "reconcile: providerDeletes=$deleted orphanDirs=$orphans")
            Result.success()
        } catch (t: Throwable) {
            Log.e(TAG, "reconcile failed", t)
            Result.retry()
        }
    }

    private suspend fun processPendingDeletes(deps: ReconcileDeps): Int {
        val rows = deps.db.pendingDeleteDao().all()
        var cleared = 0
        for (row in rows) {
            val ok = tryDeleteProvider(row.provider_id)
            if (ok) {
                deps.db.pendingDeleteDao().remove(row.provider_id)
                cleared++
            }
        }
        return cleared
    }

    /**
     * Best-effort SMS then MMS URI delete. Zero rows is still success (already gone);
     * only SecurityException / provider errors leave the pending row for retry.
     */
    private fun tryDeleteProvider(providerId: Long): Boolean {
        return try {
            applicationContext.contentResolver.delete(
                Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, providerId.toString()),
                null,
                null,
            )
            applicationContext.contentResolver.delete(
                Uri.withAppendedPath(Telephony.Mms.CONTENT_URI, providerId.toString()),
                null,
                null,
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private const val TAG = "ReconcileWorker"
        const val UNIQUE_WORK = "provider_reconcile"

        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<ReconcileWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK,
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}

data class ReconcileDeps(
    val db: com.srwalter.sms.data.db.SrwSmsDatabase,
    val messageRepository: com.srwalter.sms.domain.ports.MessageRepository,
)

object ReconcileDepsHolder {
    @Volatile
    var deps: ReconcileDeps? = null
}
