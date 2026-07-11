package com.srwalter.sms.data

import android.content.Context
import android.provider.Telephony
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.srwalter.sms.common.ImportProgressStore
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.ResolvedContact
import com.srwalter.sms.model.InboundMessageDraft
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMessageDraft

/**
 * Single-flight SMS history import from system provider.
 * Resolves contacts so conversation titles use display names when available.
 */
class SmsImportHelper(
    private val context: Context,
    private val messageRepository: MessageRepository,
    private val contactRepository: ContactRepository,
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
        var processed = 0
        // Cache lookups: many messages share the same address
        val contactCache = mutableMapOf<String, ResolvedContact?>()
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
            )
            if (cursor == null) {
                ImportProgressStore.finish(0)
                return 0
            }

            val total = cursor.count.coerceAtLeast(0)
            ImportProgressStore.start(total = total)

            var maxDate = watermark
            cursor.use {
                while (it.moveToNext()) {
                    processed++
                    val providerId = it.getLong(0)
                    if (gates.shouldSkipProviderId(providerId)) {
                        maybePublishProgress(processed, count, total)
                        continue
                    }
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
                        maybePublishProgress(processed, count, total)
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
                    if (messageRepository.findByIdempotencyKey(key) != null) {
                        maybePublishProgress(processed, count, total)
                        continue
                    }
                    val message: Message = if (type == Telephony.Sms.MESSAGE_TYPE_INBOX) {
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
                            OutboundMessageDraft(
                                idempotencyKey = key,
                                address = address,
                                body = body,
                                timestamp = date,
                                subscriptionId = subId,
                                providerSmsId = providerId,
                                providerThreadId = threadId,
                                status = MessageStatus.SENT,
                            ),
                        )
                    }
                    applyContactTitle(address, message.threadId, contactCache)
                    count++
                    maybePublishProgress(processed, count, total)
                }
            }
            db.appMetaDao().put(
                com.srwalter.sms.data.db.AppMetaEntity(appMetaKey, maxDate.toString()),
            )
            Log.i(TAG, "imported $count messages watermark=$maxDate")
        } catch (t: Throwable) {
            Log.e(TAG, "import failed", t)
            throw t
        } finally {
            db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity("sms_import_running", "0"))
            ImportProgressStore.finish(imported = count)
        }
        return count
    }

    private fun maybePublishProgress(processed: Int, imported: Int, total: Int) {
        // Throttle UI updates: every row for small sets, every 10 for large
        if (total <= 50 || processed % 10 == 0 || processed >= total) {
            ImportProgressStore.update(processed = processed, imported = imported, total = total)
        }
    }

    private suspend fun applyContactTitle(
        address: String,
        roomThreadId: Long,
        cache: MutableMap<String, ResolvedContact?>,
    ) {
        if (address.isBlank()) return
        val contact = cache.getOrPut(address) {
            try {
                contactRepository.resolve(address)
            } catch (t: Throwable) {
                Log.w(TAG, "contact resolve failed for $address", t)
                null
            }
        } ?: return
        val title = contact.displayName?.takeIf { it.isNotBlank() } ?: return
        messageRepository.linkContact(
            threadId = roomThreadId,
            address = address,
            contactId = contact.contactId,
            displayName = title,
            photoUri = contact.photoUri,
        )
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
