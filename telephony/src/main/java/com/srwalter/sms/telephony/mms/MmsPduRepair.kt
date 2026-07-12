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
        Log.i(TAG, "placeholder MMS count=${placeholders.size}")
        if (placeholders.isEmpty()) return 0

        val mmsRoot = File(context.filesDir, "mms")
        val pduFiles = mmsRoot
            .listFiles()
            ?.mapNotNull { dir ->
                val f = File(dir, "retrieveconf.bin")
                if (f.isFile && f.length() > 32) f else null
            }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
        Log.i(TAG, "retrieveconf files=${pduFiles.size} root=${mmsRoot.absolutePath}")
        if (pduFiles.isEmpty()) return 0

        var repaired = 0
        val usedMessageIds = HashSet<Long>()

        for (pduFile in pduFiles) {
            val bytes = runCatching { pduFile.readBytes() }.getOrNull() ?: continue
            val parsed = runCatching { pduParser.parseRetrieveConf(bytes) }.getOrNull() ?: continue
            val usable = parsed.parts.filterNot { isJunk(it.contentType, it.data) }
            Log.i(
                TAG,
                "pdu ${pduFile.parentFile?.name}: parts=${parsed.parts.map { it.contentType to it.data.size }} usable=${usable.size} from=${parsed.fromAddress}",
            )
            if (usable.isEmpty()) continue

            val textBody = usable
                .filter {
                    it.contentType.startsWith("text/plain", ignoreCase = true) ||
                        it.contentType.startsWith("text/html", ignoreCase = true)
                }
                .mapNotNull {
                    runCatching { it.data.toString(Charsets.UTF_8).trim() }.getOrNull()
                        ?.takeIf { t -> t.isNotBlank() && !t.startsWith("application/") }
                }
                .joinToString("\n")
                .trim()

            val hasUseful = textBody.isNotBlank() || usable.any {
                it.contentType.startsWith("image/") ||
                    it.contentType.startsWith("video/") ||
                    it.contentType.startsWith("audio/")
            }
            if (!hasUseful) {
                // Real SMIL alone doesn't fix the UI body
                Log.i(TAG, "skip pdu ${pduFile.parentFile?.name}: no text/media after filter")
                continue
            }

            val fromKey = parsed.fromAddress?.let { PhoneNormalize.normalize(it) }
            val pduTime = pduFile.lastModified()
            val candidates = placeholders
                .filter { it.id !in usedMessageIds }
                .filter { msg ->
                    // Only attach a PDU to a message near the download time (avoid
                    // rewriting older placeholders from the same sender).
                    kotlin.math.abs(msg.timestamp - pduTime) <= MATCH_WINDOW_MS
                }
                .let { list ->
                    val matched = list.filter { msg ->
                        fromKey != null && PhoneNormalize.sameAddress(msg.senderAddress, fromKey)
                    }
                    if (matched.isNotEmpty()) matched else list
                }
                .sortedBy { msg -> kotlin.math.abs(msg.timestamp - pduTime) }

            val target = candidates.firstOrNull()
            if (target == null) {
                Log.i(TAG, "no candidate for pdu from=$fromKey time=$pduTime")
                continue
            }
            val drafts = partFileWriter.writeParts(
                usable.filterNot {
                    it.contentType.equals("application/vnd.wap.mms-message", ignoreCase = true)
                },
            )
            val finalBody = textBody.ifBlank {
                when {
                    drafts.any { it.contentType.startsWith("image/") } -> "(image)"
                    else -> target.body
                }
            }
            if (finalBody == target.body && drafts.all { it.contentType.contains("smil") }) {
                // nothing better
                continue
            }

            messageRepository.replaceMessageBodyAndAttachments(target.id, finalBody, drafts)
            usedMessageIds += target.id
            repaired++
            Log.i(
                TAG,
                "repaired message=${target.id} body='${finalBody.take(40)}' parts=${drafts.size} pdu=${pduFile.parentFile?.name}",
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
        /** Max |message.timestamp - retrieveconf mtime| for pairing. */
        private const val MATCH_WINDOW_MS = 15L * 60 * 1000
    }
}
