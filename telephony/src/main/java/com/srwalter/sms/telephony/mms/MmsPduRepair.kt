package com.srwalter.sms.telephony.mms

import android.content.Context
import android.util.Log
import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsPartFileWriter
import com.srwalter.sms.domain.ports.MmsPduParser
import java.io.File

/**
 * Re-parse saved RetrieveConf PDUs and patch Room messages stuck on placeholders
 * like "(attachment)" after a bad part extract.
 */
class MmsPduRepair(
    private val context: Context,
    private val messageRepository: MessageRepository,
    private val pduParser: MmsPduParser,
    private val partFileWriter: MmsPartFileWriter,
) {
    /**
     * @return number of messages repaired
     */
    suspend fun repairPlaceholderMessages(): Int {
        val placeholders = messageRepository.listPlaceholderMms()
        if (placeholders.isEmpty()) return 0

        val pduFiles = File(context.filesDir, "mms")
            .listFiles()
            ?.mapNotNull { dir ->
                val f = File(dir, "retrieveconf.bin")
                if (f.isFile && f.length() > 32) f else null
            }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
        if (pduFiles.isEmpty()) {
            Log.i(TAG, "no retrieveconf.bin files to repair from")
            return 0
        }

        var repaired = 0
        val usedMessageIds = HashSet<Long>()

        for (pduFile in pduFiles) {
            val bytes = runCatching { pduFile.readBytes() }.getOrNull() ?: continue
            val parsed = runCatching { pduParser.parseRetrieveConf(bytes) }.getOrNull() ?: continue
            val usable = parsed.parts.filterNot { isJunk(it.contentType, it.data) }
            if (usable.isEmpty()) continue

            val textBody = usable
                .filter { it.contentType.startsWith("text/plain", ignoreCase = true) }
                .mapNotNull {
                    runCatching { it.data.toString(Charsets.UTF_8).trim() }.getOrNull()
                        ?.takeIf { t -> t.isNotBlank() }
                }
                .joinToString("\n")
                .trim()

            val hasMedia = usable.any {
                it.contentType.startsWith("image/") ||
                    it.contentType.startsWith("video/") ||
                    it.contentType.startsWith("audio/") ||
                    (it.contentType.startsWith("text/") && it.data.isNotEmpty()) ||
                    (it.contentType.contains("smil", ignoreCase = true) &&
                        it.data.toString(Charsets.UTF_8).contains("<smil", ignoreCase = true))
            }
            if (textBody.isBlank() && !hasMedia) continue

            val fromKey = parsed.fromAddress?.let { PhoneNormalize.normalize(it) }
            val candidates = placeholders
                .filter { it.id !in usedMessageIds }
                .filter { msg ->
                    fromKey == null ||
                        PhoneNormalize.sameAddress(msg.senderAddress, fromKey) ||
                        PhoneNormalize.normalize(msg.senderAddress) == fromKey
                }
                .sortedBy { msg ->
                    kotlin.math.abs(msg.timestamp - pduFile.lastModified())
                }

            val target = candidates.firstOrNull() ?: continue
            val drafts = partFileWriter.writeParts(
                usable.filterNot {
                    it.contentType.equals("application/vnd.wap.mms-message", ignoreCase = true)
                },
            )
            if (drafts.isEmpty() && textBody.isBlank()) continue

            val body = textBody.ifBlank {
                when {
                    drafts.any { it.contentType.startsWith("image/") } -> "(image)"
                    drafts.any { !it.contentType.contains("smil", ignoreCase = true) } -> "(attachment)"
                    else -> target.body
                }
            }
            // Prefer a real body over remaining placeholders
            val finalBody = if (textBody.isNotBlank()) textBody else body
            if (finalBody == target.body && drafts.isEmpty()) continue

            messageRepository.replaceMessageBodyAndAttachments(target.id, finalBody, drafts)
            usedMessageIds += target.id
            repaired++
            Log.i(
                TAG,
                "repaired message=${target.id} body='${finalBody.take(40)}' parts=${drafts.size} from=${pduFile.parentFile?.name}",
            )
        }
        return repaired
    }

    private fun isJunk(contentType: String, data: ByteArray): Boolean {
        if (data.isEmpty()) return true
        if (contentType.contains("smil", ignoreCase = true)) {
            val s = runCatching { data.toString(Charsets.UTF_8) }.getOrDefault("")
            if (!s.contains('<') || s.length < 20) return true
            if (s.contains("application/smil") && !s.contains("<smil", ignoreCase = true)) return true
        }
        if (contentType.startsWith("text/") && data.size < 48) {
            val s = runCatching { data.toString(Charsets.UTF_8).trim() }.getOrDefault("")
            if (s.startsWith("application/", ignoreCase = true)) return true
        }
        return false
    }

    companion object {
        private const val TAG = "MmsPduRepair"
    }
}
