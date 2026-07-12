package com.srwalter.sms.telephony.mms

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.srwalter.sms.domain.DownloadMmsUseCase
import com.srwalter.sms.domain.ports.MmsDownloadResult
import java.util.concurrent.TimeUnit

/**
 * WorkManager-backed MMS retrieve (PR13).
 */
class MmsDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val pendingId = inputData.getLong(KEY_PENDING_ID, -1L)
        if (pendingId < 0) return Result.failure()
        val force = inputData.getBoolean(KEY_FORCE, false)
        val deps = MmsDownloadDepsHolder.deps
        if (deps == null) {
            Log.w(TAG, "deps missing; retry")
            return Result.retry()
        }
        return try {
            when (val r = deps.useCase.download(pendingId, force = force)) {
                is MmsDownloadResult.Ok -> {
                    Log.i(TAG, "downloaded pending=$pendingId path=${r.localPath}")
                    Result.success()
                }
                is MmsDownloadResult.WaitingForMobileData -> {
                    Log.i(TAG, "download waiting for mobile data pending=$pendingId: $r")
                    // Retry later when connectivity changes; do not mark success or KEEP blocks re-enqueue.
                    Result.retry()
                }
                is MmsDownloadResult.NeedsUserConfirm -> {
                    Log.i(TAG, "download needs user confirm pending=$pendingId: $r")
                    Result.success() // wait for manual Download (force=REPLACE)
                }
                is MmsDownloadResult.Failed -> {
                    Log.w(TAG, "download failed pending=$pendingId: ${r.detail} retryable=${r.retryable}")
                    if (r.retryable && runAttemptCount < 4) Result.retry() else Result.failure()
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "worker error", t)
            if (runAttemptCount < 4) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "MmsDownloadWorker"
        const val KEY_PENDING_ID = "pending_id"
        const val KEY_FORCE = "force"

        fun enqueue(context: Context, pendingId: Long, force: Boolean = false) {
            // Manual/force: no network constraint so WorkManager does not sit idle when
            // CONNECTED is flaky; transport itself requires MMS/cellular.
            val builder = OneTimeWorkRequestBuilder<MmsDownloadWorker>()
                .setInputData(
                    workDataOf(
                        KEY_PENDING_ID to pendingId,
                        KEY_FORCE to force,
                    ),
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            if (!force) {
                builder.setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
            }
            WorkManager.getInstance(context).enqueueUniqueWork(
                "mms_download_$pendingId",
                if (force) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                builder.build(),
            )
        }

        fun enqueueAllPending(context: Context, ids: List<Long>) {
            // REPLACE so enabling MMS re-runs items previously deferred/failed.
            ids.forEach { enqueue(context, it, force = true) }
        }
    }
}

data class MmsDownloadDeps(
    val useCase: DownloadMmsUseCase,
)

object MmsDownloadDepsHolder {
    @Volatile
    var deps: MmsDownloadDeps? = null
}
