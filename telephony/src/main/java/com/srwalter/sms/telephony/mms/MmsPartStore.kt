package com.srwalter.sms.telephony.mms

import android.content.Context
import com.srwalter.sms.domain.ports.ParsedMmsPart
import com.srwalter.sms.model.AttachmentDraft
import java.io.File
import java.util.UUID

/**
 * Persist decoded MMS parts under files/mms/{messageUuid}/{partIndex}_{safeName}.
 */
object MmsPartStore {

    fun writeParts(
        context: Context,
        parts: List<ParsedMmsPart>,
        messageUuid: String = UUID.randomUUID().toString().replace("-", "").take(16),
    ): List<AttachmentDraft> {
        val dir = File(context.filesDir, "mms/$messageUuid").apply { mkdirs() }
        return parts.mapIndexed { index, part ->
            val safe = safeName(part.name ?: defaultName(part.contentType, index))
            val file = File(dir, "${index}_$safe")
            file.writeBytes(part.data)
            AttachmentDraft(
                partIndex = index,
                contentType = part.contentType,
                fileName = safe,
                localPath = file.absolutePath,
                sizeBytes = part.data.size.toLong(),
            )
        }
    }

    private fun safeName(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return cleaned.ifBlank { "part.bin" }
    }

    private fun defaultName(mime: String, index: Int): String {
        val ext = when {
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            mime.contains("png") -> "png"
            mime.contains("gif") -> "gif"
            mime.startsWith("text/") -> "txt"
            mime.contains("smil") -> "smil"
            else -> "bin"
        }
        return "part$index.$ext"
    }
}
