package com.srwalter.sms.data

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ports.HistoryMmsImportRow
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.model.AttachmentDraft
import java.io.File

/**
 * Best-effort MMS history import from Telephony provider (PR16).
 * Copies part bytes into files/mms/import_{id}/ for offline display.
 */
class MmsImportHelper(
    private val context: Context,
    private val messageRepository: MessageRepository,
    private val gates: ProviderWriteGates,
) {
    /**
     * @return number of newly imported MMS messages
     */
    suspend fun importMms(
        maxMessages: Int? = 200,
        pendingDeletes: Set<Long> = emptySet(),
    ): Int {
        val sortOrder = buildString {
            append(Telephony.Mms.DATE)
            append(" DESC")
            if (maxMessages != null && maxMessages > 0) {
                append(" LIMIT ")
                append(maxMessages)
            }
        }
        val selection = "${Telephony.Mms.MESSAGE_BOX} IN (?, ?)"
        val selectionArgs = arrayOf(
            Telephony.Mms.MESSAGE_BOX_INBOX.toString(),
            Telephony.Mms.MESSAGE_BOX_SENT.toString(),
        )
        val cursor = try {
            context.contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                arrayOf(
                    Telephony.Mms._ID,
                    Telephony.Mms.THREAD_ID,
                    Telephony.Mms.DATE,
                    Telephony.Mms.MESSAGE_BOX,
                    Telephony.Mms.READ,
                    Telephony.Mms.SUBJECT,
                    Telephony.Mms.SUBSCRIPTION_ID,
                ),
                selection,
                selectionArgs,
                sortOrder,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "MMS query failed", t)
            return 0
        } ?: return 0

        val chunk = ArrayList<HistoryMmsImportRow>(50)
        var imported = 0
        cursor.use {
            while (it.moveToNext()) {
                val providerId = it.getLong(0)
                if (providerId in pendingDeletes || gates.shouldSkipProviderId(providerId)) {
                    continue
                }
                val threadId = it.getLong(1)
                // Telephony.Mms.DATE is seconds
                val dateSec = it.getLong(2)
                val dateMs = if (dateSec < 10_000_000_000L) dateSec * 1000L else dateSec
                val box = it.getInt(3)
                val read = it.getInt(4) != 0
                val subject = it.getString(5)
                val subId = if (it.isNull(6)) -1 else it.getInt(6)
                val isInbound = box == Telephony.Mms.MESSAGE_BOX_INBOX

                val (address, sender) = resolveAddresses(providerId, isInbound)
                if (address.isBlank()) continue

                val body = extractTextBody(providerId)
                val parts = copyParts(providerId)
                val key = Idempotency.sha256Hex(
                    listOf("mms-import", providerId.toString(), address, dateMs.toString()).joinToString("|"),
                )
                chunk.add(
                    HistoryMmsImportRow(
                        providerMmsId = providerId,
                        address = PhoneNormalize.normalize(address),
                        senderAddress = PhoneNormalize.normalize(sender.ifBlank { address }),
                        body = body,
                        subject = subject,
                        timestamp = dateMs,
                        isInbound = isInbound,
                        providerThreadId = threadId,
                        subscriptionId = subId,
                        read = read,
                        idempotencyKey = key,
                        attachments = parts,
                    ),
                )
                if (chunk.size >= 25) {
                    imported += messageRepository.importMmsHistoryBatch(chunk)
                    chunk.clear()
                }
            }
        }
        if (chunk.isNotEmpty()) {
            imported += messageRepository.importMmsHistoryBatch(chunk)
        }
        Log.i(TAG, "MMS import complete: +$imported")
        return imported
    }

    private fun resolveAddresses(mmsId: Long, isInbound: Boolean): Pair<String, String> {
        var from: String? = null
        var to: String? = null
        try {
            context.contentResolver.query(
                Uri.parse("content://mms/$mmsId/addr"),
                arrayOf("address", "type"),
                null,
                null,
                null,
            )?.use { c ->
                val aIdx = c.getColumnIndex("address")
                val tIdx = c.getColumnIndex("type")
                while (c.moveToNext()) {
                    val addr = if (aIdx >= 0) c.getString(aIdx) else null
                    val type = if (tIdx >= 0) c.getInt(tIdx) else -1
                    if (addr.isNullOrBlank()) continue
                    when (type) {
                        137 -> from = addr // FROM
                        151 -> if (to == null) to = addr // TO
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "addr query failed for $mmsId", t)
        }
        return if (isInbound) {
            val a = from ?: to ?: ""
            a to (from ?: a)
        } else {
            val a = to ?: from ?: ""
            a to a
        }
    }

    private fun extractTextBody(mmsId: Long): String {
        val texts = ArrayList<String>()
        try {
            context.contentResolver.query(
                Uri.parse("content://mms/part"),
                arrayOf("_id", "ct", "text"),
                "mid=?",
                arrayOf(mmsId.toString()),
                null,
            )?.use { c ->
                val idIdx = c.getColumnIndex("_id")
                val typeIdx = c.getColumnIndex("ct")
                val textIdx = c.getColumnIndex("text")
                while (c.moveToNext()) {
                    val type = if (typeIdx >= 0) c.getString(typeIdx).orEmpty() else ""
                    if (!type.startsWith("text/plain", ignoreCase = true)) continue
                    val text = if (textIdx >= 0) c.getString(textIdx) else null
                    if (!text.isNullOrBlank()) {
                        texts += text
                    } else {
                        val partId = if (idIdx >= 0) c.getLong(idIdx) else -1L
                        if (partId >= 0) {
                            runCatching {
                                context.contentResolver.openInputStream(
                                    Uri.parse("content://mms/part/$partId"),
                                )?.use { stream -> stream.readBytes().toString(Charsets.UTF_8) }
                            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { texts += it }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "text body extract failed for $mmsId", t)
        }
        return texts.joinToString("\n").trim()
    }

    private fun copyParts(mmsId: Long): List<AttachmentDraft> {
        val out = ArrayList<AttachmentDraft>()
        val dir = File(context.filesDir, "mms/import_$mmsId").apply { mkdirs() }
        try {
            context.contentResolver.query(
                Uri.parse("content://mms/part"),
                arrayOf("_id", "ct", "name", "cl"),
                "mid=?",
                arrayOf(mmsId.toString()),
                null,
            )?.use { c ->
                val idIdx = c.getColumnIndex("_id")
                val typeIdx = c.getColumnIndex("ct")
                val nameIdx = c.getColumnIndex("name")
                val locIdx = c.getColumnIndex("cl")
                var index = 0
                while (c.moveToNext()) {
                    val type = if (typeIdx >= 0) c.getString(typeIdx).orEmpty() else ""
                    if (type.isBlank() ||
                        type.equals("application/smil", ignoreCase = true) ||
                        type.startsWith("text/plain", ignoreCase = true)
                    ) {
                        continue
                    }
                    val partId = if (idIdx >= 0) c.getLong(idIdx) else -1L
                    if (partId < 0) continue
                    val nameRaw = (if (nameIdx >= 0) c.getString(nameIdx) else null)
                        ?: (if (locIdx >= 0) c.getString(locIdx) else null)
                        ?: "part$index"
                    val safe = nameRaw.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
                    val file = File(dir, "${index}_$safe")
                    val bytes = runCatching {
                        context.contentResolver.openInputStream(
                            Uri.parse("content://mms/part/$partId"),
                        )?.use { stream -> stream.readBytes() }
                    }.getOrNull()
                    if (bytes == null || bytes.isEmpty()) continue
                    file.writeBytes(bytes)
                    out += AttachmentDraft(
                        partIndex = index,
                        contentType = type,
                        fileName = safe,
                        localPath = file.absolutePath,
                        sizeBytes = bytes.size.toLong(),
                        providerPartId = partId,
                    )
                    index++
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "copyParts failed for $mmsId", t)
        }
        return out
    }

    companion object {
        private const val TAG = "MmsImport"
    }
}
