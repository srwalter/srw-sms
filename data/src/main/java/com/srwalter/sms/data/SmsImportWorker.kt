package com.srwalter.sms.data

import android.content.Context
import android.provider.Telephony
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.model.InboundMessageDraft
/**
 * Single-flight SMS history import from system provider.
 */
class SmsImportHelper(
    private val context: Context,
    private val messageRepository: MessageRepository,
    private val gates: ProviderWriteGates,
    private val appMetaKey: String = "sms_import_watermark",
) {
    suspend fun importOnce(db: com.srwalter.sms.data.db.SrwSmsDatabase): Int {
        // Simple single-flight via app_meta lock
        val lock = db.appMetaDao().get("sms_import_running")
        if (lock == "1") {
            Log.i(TAG, "import already running")
            return 0
        }
        db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity("sms_import_running", "1"))
        var count = 0
        try {
            val watermark = db.appMetaDao().get(appMetaKey)?.toLongOrNull() ?: 0L
            val cursor = context.contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(
                    Telephony.Sms._ID,
                    Telephony.Sms.ADDRESS,
                    Telephony.Sms.BODY,
                    Telephony.Sms.DATE,
                    Telephony.Sms.TYPE,
                    Telephony.Sms.THREAD_ID,
                    Telephony.Sms.SUBSCRIPTION_ID,
                    Telephony.Sms.READ,
                ),
                "${Telephony.Sms.DATE} > ?",
                arrayOf(watermark.toString()),
                "${Telephony.Sms.DATE} ASC",
            ) ?: return 0

            var maxDate = watermark
            cursor.use {
                while (it.moveToNext()) {
                    val providerId = it.getLong(0)
                    if (gates.shouldSkipProviderId(providerId)) continue
                    val address = it.getString(1).orEmpty()
                    val body = it.getString(2).orEmpty()
                    val date = it.getLong(3)
                    val type = it.getInt(4)
                    val threadId = it.getLong(5)
                    val subId = it.getInt(6)
                    maxDate = maxOf(maxDate, date)
                    if (type != Telephony.Sms.MESSAGE_TYPE_INBOX &&
                        type != Telephony.Sms.MESSAGE_TYPE_SENT
                    ) {
                        continue
                    }
                    val key = Idempotency.smsKey(
                        subscriptionId = subId,
                        originatingAddress = address,
                        serviceCenter = null,
                        timestampMillis = date,
                        body = body,
                        pduBlobSha256OrEmpty = "import:$providerId",
                        format = "import",
                    )
                    if (messageRepository.findByIdempotencyKey(key) != null) continue
                    if (type == Telephony.Sms.MESSAGE_TYPE_INBOX) {
                        messageRepository.upsertInbound(
                            InboundMessageDraft(
                                idempotencyKey = key,
                                address = address,
                                senderAddress = address,
                                body = body,
                                timestamp = date,
                                subscriptionId = subId,
                                providerSmsId = providerId,
                                providerThreadId = threadId,
                                isSpam = false,
                                needsProviderSync = false,
                            ),
                        )
                    } else {
                        messageRepository.upsertOutbound(
                            com.srwalter.sms.model.OutboundMessageDraft(
                                idempotencyKey = key,
                                address = address,
                                body = body,
                                timestamp = date,
                                subscriptionId = subId,
                                providerSmsId = providerId,
                                providerThreadId = threadId,
                                status = com.srwalter.sms.model.MessageStatus.SENT,
                            ),
                        )
                    }
                    count++
                }
            }
            db.appMetaDao().put(
                com.srwalter.sms.data.db.AppMetaEntity(appMetaKey, maxDate.toString()),
            )
            Log.i(TAG, "imported $count messages watermark=$maxDate")
        } finally {
            db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity("sms_import_running", "0"))
        }
        return count
    }

    companion object {
        private const val TAG = "SmsImport"
        const val UNIQUE_WORK = "sms_history_import"

        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<SmsImportWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK,
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}

/**
 * Minimal Worker without Hilt WorkerFactory — uses application-held graph via EntryPoint-like static.
 */
class SmsImportWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val deps = ImportDepsHolder.deps ?: return Result.retry()
        return try {
            deps.helper.importOnce(deps.db)
            Result.success()
        } catch (t: Throwable) {
            Log.e("SmsImportWorker", "failed", t)
            Result.retry()
        }
    }
}

data class ImportDeps(
    val helper: SmsImportHelper,
    val db: com.srwalter.sms.data.db.SrwSmsDatabase,
)

object ImportDepsHolder {
    @Volatile
    var deps: ImportDeps? = null
}
