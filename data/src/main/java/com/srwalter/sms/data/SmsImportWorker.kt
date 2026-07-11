package com.srwalter.sms.data

import android.content.Context
import android.provider.Telephony
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.srwalter.sms.common.ImportDefaults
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
 * Imports the most recent [maxMessages] (or all if null), newest first.
 * Resolves contacts so conversation titles use display names when available.
 */
class SmsImportHelper(
    private val context: Context,
    private val messageRepository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val gates: ProviderWriteGates,
) {
    /**
     * @param maxMessages cap on rows to consider (newest first); null = no cap.
     */
    suspend fun importOnce(
        db: com.srwalter.sms.data.db.SrwSmsDatabase,
        maxMessages: Int? = ImportDefaults.DEFAULT_MESSAGE_LIMIT,
    ): Int {
        val lock = db.appMetaDao().get(META_IMPORT_RUNNING)
        if (lock == "1") {
            Log.i(TAG, "import already running")
            return 0
        }
        db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity(META_IMPORT_RUNNING, "1"))
        var count = 0
        var processed = 0
        val contactCache = mutableMapOf<String, ResolvedContact?>()
        try {
            val sortOrder = buildString {
                append(Telephony.Sms.DATE)
                append(" DESC")
                if (maxMessages != null && maxMessages > 0) {
                    // Common Android provider convention for LIMIT
                    append(" LIMIT ")
                    append(maxMessages)
                }
            }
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
                null,
                null,
                sortOrder,
            )
            if (cursor == null) {
                ImportProgressStore.finish(0)
                return 0
            }

            val total = cursor.count.coerceAtLeast(0)
            ImportProgressStore.start(total = total)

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
                com.srwalter.sms.data.db.AppMetaEntity(META_IMPORT_PROMPT_DONE, "1"),
            )
            Log.i(TAG, "imported $count messages (limit=$maxMessages)")
        } catch (t: Throwable) {
            Log.e(TAG, "import failed", t)
            throw t
        } finally {
            db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity(META_IMPORT_RUNNING, "0"))
            ImportProgressStore.finish(imported = count)
        }
        return count
    }

    suspend fun isImportPromptDone(db: com.srwalter.sms.data.db.SrwSmsDatabase): Boolean =
        db.appMetaDao().get(META_IMPORT_PROMPT_DONE) == "1"

    suspend fun markImportPromptDone(db: com.srwalter.sms.data.db.SrwSmsDatabase) {
        db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity(META_IMPORT_PROMPT_DONE, "1"))
    }

    private fun maybePublishProgress(processed: Int, imported: Int, total: Int) {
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
        const val KEY_MAX_MESSAGES = "max_messages"
        /** Work input: use -1 for unlimited. */
        const val UNLIMITED = -1
        const val META_IMPORT_RUNNING = "sms_import_running"
        const val META_IMPORT_PROMPT_DONE = "sms_import_prompt_done"

        fun enqueue(context: Context, maxMessages: Int? = ImportDefaults.DEFAULT_MESSAGE_LIMIT) {
            val limit = maxMessages ?: UNLIMITED
            val data = Data.Builder()
                .putInt(KEY_MAX_MESSAGES, limit)
                .build()
            val req = OneTimeWorkRequestBuilder<SmsImportWorker>()
                .setInputData(data)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK,
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}

class SmsImportWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val deps = ImportDepsHolder.deps ?: return Result.retry()
        val raw = inputData.getInt(SmsImportHelper.KEY_MAX_MESSAGES, ImportDefaults.DEFAULT_MESSAGE_LIMIT)
        val maxMessages = if (raw == SmsImportHelper.UNLIMITED) null else raw
        return try {
            deps.helper.importOnce(deps.db, maxMessages = maxMessages)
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
