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
import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.HistoryImportRow
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.ResolvedContact

/**
 * Single-flight SMS history import from system provider.
 *
 * Pipeline:
 * 1. Query provider (newest first, optional LIMIT)
 * 2. Buffer rows into memory in chunks
 * 3. [MessageRepository.importHistoryBatch] — one Room transaction per chunk
 * 4. Contact resolve once per unique address, then link (one recompute per thread)
 */
class SmsImportHelper(
    private val context: Context,
    private val messageRepository: MessageRepository,
    private val contactRepository: ContactRepository,
    private val gates: ProviderWriteGates,
    private val selfNumbers: () -> Set<String> = { emptySet() },
) {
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
        var imported = 0
        var processed = 0
        try {
            val sortOrder = buildString {
                append(Telephony.Sms.DATE)
                append(" DESC")
                if (maxMessages != null && maxMessages > 0) {
                    append(" LIMIT ")
                    append(maxMessages)
                }
            }
            // Filter to inbox+sent in the query so we don't burn progress on drafts/outbox.
            val selection = "${Telephony.Sms.TYPE} IN (?, ?)"
            val selectionArgs = arrayOf(
                Telephony.Sms.MESSAGE_TYPE_INBOX.toString(),
                Telephony.Sms.MESSAGE_TYPE_SENT.toString(),
            )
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
                selection,
                selectionArgs,
                sortOrder,
            )
            if (cursor == null) {
                ImportProgressStore.finish(0)
                return 0
            }

            val total = cursor.count.coerceAtLeast(0)
            ImportProgressStore.start(total = total)

            val pendingDeletes = db.pendingDeleteDao().all().map { it.provider_id }.toHashSet()
            val contactCache = mutableMapOf<String, ResolvedContact?>()
            // addressKey -> room thread id after batch (filled as we import)
            val addressKeysTouched = LinkedHashSet<String>()
            val chunk = ArrayList<HistoryImportRow>(CHUNK_SIZE)

            suspend fun flushChunk() {
                if (chunk.isEmpty()) return
                val n = messageRepository.importHistoryBatch(chunk)
                imported += n
                for (row in chunk) {
                    addressKeysTouched.add(PhoneNormalize.normalizedAddressKey(listOf(row.address)))
                }
                chunk.clear()
                ImportProgressStore.update(processed = processed, imported = imported, total = total)
            }

            cursor.use {
                while (it.moveToNext()) {
                    processed++
                    val providerId = it.getLong(0)
                    if (providerId in pendingDeletes || gates.shouldSkipProviderId(providerId)) {
                        maybePublishProgress(processed, imported, total)
                        continue
                    }
                    val address = it.getString(1).orEmpty()
                    val body = it.getString(2).orEmpty()
                    val date = it.getLong(3)
                    val type = it.getInt(4)
                    val threadId = it.getLong(5)
                    val subId = it.getInt(6)
                    val read = it.getInt(7) != 0
                    val isInbound = type == Telephony.Sms.MESSAGE_TYPE_INBOX
                    val key = Idempotency.smsKey(
                        subscriptionId = subId,
                        originatingAddress = address,
                        serviceCenter = null,
                        timestampMillis = date,
                        body = body,
                        pduBlobSha256OrEmpty = "import:$providerId",
                        format = "import",
                    )
                    chunk.add(
                        HistoryImportRow(
                            providerSmsId = providerId,
                            address = address,
                            body = body,
                            timestamp = date,
                            isInbound = isInbound,
                            providerThreadId = threadId,
                            subscriptionId = subId,
                            read = read,
                            idempotencyKey = key,
                        ),
                    )
                    if (chunk.size >= CHUNK_SIZE) {
                        flushChunk()
                    } else {
                        maybePublishProgress(processed, imported, total)
                    }
                }
            }
            flushChunk()

            // PR16: best-effort MMS history after SMS (same single-flight lock)
            val mmsImported = try {
                MmsImportHelper(
                    context,
                    messageRepository,
                    gates,
                    selfNumbers = selfNumbers,
                ).importMms(
                    maxMessages = maxMessages?.coerceAtMost(500) ?: 500,
                    pendingDeletes = pendingDeletes,
                )
            } catch (t: Throwable) {
                Log.w(TAG, "MMS import failed (continuing)", t)
                0
            }
            imported += mmsImported
            if (mmsImported > 0) {
                ImportProgressStore.update(processed = processed, imported = imported, total = total)
            }

            // Contact titles: every address in each SMS thread key (group peers via refresh below)
            applyContactsForImportedAddresses(addressKeysTouched, contactCache)
            // Full refresh so group MMS threads just imported get contact_id on all peers
            runCatching {
                messageRepository.refreshContactLinks { addr ->
                    contactCache.getOrPut(addr) {
                        try {
                            contactRepository.resolve(addr)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }

            // Collapse threads that differ only by phone format (502… vs +1502…)
            val merged = messageRepository.rekeyAndMergeDuplicateThreads()
            if (merged > 0) {
                Log.i(TAG, "merged $merged duplicate threads after import")
            }

            // PR16: orphan media GC after import
            runCatching {
                val n = MmsOrphanGc.run(context, messageRepository)
                if (n > 0) Log.i(TAG, "orphan GC removed $n dirs")
            }

            db.appMetaDao().put(
                com.srwalter.sms.data.db.AppMetaEntity(META_IMPORT_PROMPT_DONE, "1"),
            )
            Log.i(
                TAG,
                "imported $imported messages (sms+mms, mms=+$mmsImported, limit=$maxMessages, scanned=$processed)",
            )
        } catch (t: Throwable) {
            Log.e(TAG, "import failed", t)
            throw t
        } finally {
            db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity(META_IMPORT_RUNNING, "0"))
            ImportProgressStore.finish(imported = imported)
        }
        return imported
    }

    private suspend fun applyContactsForImportedAddresses(
        addressKeys: Set<String>,
        contactCache: MutableMap<String, ResolvedContact?>,
    ) {
        for (key in addressKeys) {
            val thread = messageRepository.getThreadByAddressKey(key) ?: continue
            val addresses = key.split('\u001F').filter { it.isNotEmpty() }
            for (address in addresses) {
                if (address.any { it.isLetter() }) continue
                val contact = contactCache.getOrPut(address) {
                    try {
                        contactRepository.resolve(address)
                    } catch (t: Throwable) {
                        Log.w(TAG, "contact resolve failed for $address", t)
                        null
                    }
                } ?: continue
                messageRepository.linkContact(
                    threadId = thread.id,
                    address = address,
                    contactId = contact.contactId,
                    displayName = contact.displayName,
                    photoUri = contact.photoUri,
                )
            }
        }
    }

    suspend fun isImportPromptDone(db: com.srwalter.sms.data.db.SrwSmsDatabase): Boolean =
        db.appMetaDao().get(META_IMPORT_PROMPT_DONE) == "1"

    suspend fun markImportPromptDone(db: com.srwalter.sms.data.db.SrwSmsDatabase) {
        db.appMetaDao().put(com.srwalter.sms.data.db.AppMetaEntity(META_IMPORT_PROMPT_DONE, "1"))
    }

    private fun maybePublishProgress(processed: Int, imported: Int, total: Int) {
        if (total <= 50 || processed % 25 == 0 || processed >= total) {
            ImportProgressStore.update(processed = processed, imported = imported, total = total)
        }
    }

    companion object {
        private const val TAG = "SmsImport"
        private const val CHUNK_SIZE = 100
        const val UNIQUE_WORK = "sms_history_import"
        const val KEY_MAX_MESSAGES = "max_messages"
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
