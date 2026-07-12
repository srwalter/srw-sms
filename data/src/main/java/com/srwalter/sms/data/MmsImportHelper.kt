package com.srwalter.sms.data

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.srwalter.sms.common.ImportProgressStore
import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.domain.GroupParticipants
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.ports.HistoryMmsImportRow
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.model.AttachmentDraft
import java.io.File

/**
 * Best-effort MMS history import from Telephony provider (PR16).
 * Copies part bytes into files/mms/import_{id}/ for offline display.
 * Group MMS: all addr rows (From/To/Cc) → remote participant set for thread key.
 */
class MmsImportHelper(
    private val context: Context,
    private val messageRepository: MessageRepository,
    private val gates: ProviderWriteGates,
    private val selfNumbers: () -> Set<String> = { emptySet() },
) {
    /**
     * @return number of newly imported MMS messages
     */
    /**
     * @param importedSoFar SMS messages already imported this run (for cumulative UI total)
     */
    suspend fun importMms(
        maxMessages: Int? = 200,
        pendingDeletes: Set<Long> = emptySet(),
        importedSoFar: Int = 0,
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

        val total = cursor.count.coerceAtLeast(0)
        ImportProgressStore.beginPhase("MMS", total = total, importedSoFar = importedSoFar)

        val self = selfNumbers()
        val chunk = ArrayList<HistoryMmsImportRow>(50)
        var imported = 0
        var processed = 0
        var skippedNoAddr = 0
        var groupCount = 0
        cursor.use {
            while (it.moveToNext()) {
                processed++
                val providerId = it.getLong(0)
                if (providerId in pendingDeletes || gates.shouldSkipProviderId(providerId)) {
                    maybePublishMmsProgress(processed, imported + importedSoFar, total)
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

                val roster = resolveRoster(providerId, isInbound, self)
                if (roster.peers.isEmpty() && roster.sender.isBlank()) {
                    skippedNoAddr++
                    maybePublishMmsProgress(processed, imported + importedSoFar, total)
                    continue
                }
                if (roster.peers.size > 1) groupCount++

                val body = extractTextBody(providerId)
                val parts = copyParts(providerId)
                val primary = roster.peers.firstOrNull()
                    ?: roster.sender.takeIf { it.isNotBlank() }
                    ?: continue
                val sender = roster.sender.ifBlank { primary }
                val key = Idempotency.sha256Hex(
                    listOf(
                        "mms-import",
                        providerId.toString(),
                        roster.peers.sorted().joinToString(",").ifBlank { primary },
                        dateMs.toString(),
                    ).joinToString("|"),
                )
                chunk.add(
                    HistoryMmsImportRow(
                        providerMmsId = providerId,
                        address = primary,
                        senderAddress = sender,
                        body = body,
                        subject = subject,
                        timestamp = dateMs,
                        isInbound = isInbound,
                        providerThreadId = threadId,
                        subscriptionId = subId,
                        read = read,
                        idempotencyKey = key,
                        attachments = parts,
                        recipients = roster.peers.ifEmpty { listOf(primary) },
                    ),
                )
                if (chunk.size >= 25) {
                    imported += messageRepository.importMmsHistoryBatch(chunk)
                    chunk.clear()
                    ImportProgressStore.update(
                        processed = processed,
                        imported = imported + importedSoFar,
                        total = total,
                        phase = "MMS",
                    )
                } else {
                    maybePublishMmsProgress(processed, imported + importedSoFar, total)
                }
            }
        }
        if (chunk.isNotEmpty()) {
            imported += messageRepository.importMmsHistoryBatch(chunk)
        }
        ImportProgressStore.update(
            processed = total,
            imported = imported + importedSoFar,
            total = total,
            phase = "MMS",
        )
        Log.i(TAG, "MMS import complete: +$imported groups≈$groupCount skippedNoAddr=$skippedNoAddr")
        return imported
    }

    private fun maybePublishMmsProgress(processed: Int, imported: Int, total: Int) {
        if (total <= 50 || processed % 10 == 0 || processed >= total) {
            ImportProgressStore.update(
                processed = processed,
                imported = imported,
                total = total,
                phase = "MMS",
            )
        }
    }

    /**
     * Collect From/To/Cc from content://mms/{id}/addr and build remote peer list.
     */
    private fun resolveRoster(
        mmsId: Long,
        isInbound: Boolean,
        self: Set<String>,
    ): Roster {
        var from: String? = null
        val tos = ArrayList<String>()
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
                    if (addr.equals("insert-address-token", ignoreCase = true)) continue
                    when (type) {
                        TYPE_FROM -> if (from == null) from = addr
                        TYPE_TO, TYPE_CC, TYPE_BCC -> tos += addr
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "addr query failed for $mmsId", t)
        }

        val fromN = from?.let { PhoneNormalize.normalize(it) }?.takeIf { it.isNotEmpty() }
        val toN = tos.map { PhoneNormalize.normalize(it) }.filter { it.isNotEmpty() }.distinct()

        // Outbound: From is often missing or insert-token; peers are all To/Cc.
        // Inbound: From is sender; peers = From + To − self.
        val peers = if (isInbound) {
            GroupParticipants.remoteParticipants(
                from = fromN,
                toAddresses = toN,
                selfNumbers = self,
            )
        } else {
            // Sent: exclude self from To list; if only one To, that's the peer.
            val remoteTo = toN.filter { addr ->
                self.none { s -> PhoneNormalize.sameAddress(s, addr) }
            }
            when {
                remoteTo.size >= 2 -> remoteTo
                remoteTo.isNotEmpty() -> remoteTo
                // No self knowledge: keep all To addresses as the group
                toN.size >= 2 -> toN
                toN.isNotEmpty() -> toN
                fromN != null && self.none { PhoneNormalize.sameAddress(it, fromN) } -> listOf(fromN)
                else -> emptyList()
            }
        }

        val sender = when {
            isInbound -> fromN ?: peers.firstOrNull().orEmpty()
            else -> peers.firstOrNull().orEmpty()
        }
        return Roster(sender = sender, peers = peers)
    }

    private data class Roster(val sender: String, val peers: List<String>)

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
                    if (type.isBlank() || type.startsWith("text/plain", ignoreCase = true)) {
                        // Body text is handled separately; SMIL is kept for presentation layout.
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
        // PduHeaders / Telephony.Mms.Addr type values
        private const val TYPE_BCC = 0x81 // 129
        private const val TYPE_CC = 0x82 // 130
        private const val TYPE_FROM = 0x89 // 137
        private const val TYPE_TO = 0x97 // 151
    }
}
