package com.srwalter.sms.domain

import com.srwalter.sms.model.Attachment

/**
 * Resolve a parsed SMIL document against on-disk MMS parts for thread UI.
 */
object SmilPresentationBuilder {

    fun isSmilContentType(contentType: String): Boolean {
        val ct = contentType.substringBefore(';').trim()
        return ct.equals("application/smil", ignoreCase = true) ||
            ct.equals("application/smil+xml", ignoreCase = true)
    }

    /**
     * @param smilXml raw SMIL document text
     * @param attachments all parts for the message (may include the SMIL part itself)
     */
    fun build(smilXml: String, attachments: List<Attachment>): SmilPresentation? {
        val doc = SmilParser.parse(smilXml) ?: return null
        val smilIds = attachments.filter { isSmilContentType(it.contentType) }.map { it.id }.toSet()
        val media = attachments.filterNot { it.id in smilIds }
        val used = HashSet<Long>()
        val slides = doc.pars.map { par ->
            val elements = par.refs.mapNotNull { ref ->
                val att = matchAttachment(ref.src, media) ?: return@mapNotNull null
                used += att.id
                resolveElement(ref, att)
            }
            SmilSlide(durationMs = par.durationMs, elements = elements)
        }.filter { it.elements.isNotEmpty() }

        if (slides.isEmpty()) return null

        val extras = media.filterNot { it.id in used }
        return SmilPresentation(
            slides = slides,
            extras = extras,
            smilAttachmentIds = smilIds,
        )
    }

    /**
     * If [attachments] contains a SMIL part, load its text via [readText] and build a presentation.
     */
    fun buildFromAttachments(
        attachments: List<Attachment>,
        readText: (Attachment) -> String?,
    ): SmilPresentation? {
        val smil = attachments.firstOrNull { isSmilContentType(it.contentType) } ?: return null
        val xml = readText(smil)?.takeIf { it.isNotBlank() } ?: return null
        return build(xml, attachments)
    }

    internal fun matchAttachment(src: String, candidates: List<Attachment>): Attachment? {
        if (candidates.isEmpty()) return null
        val cleaned = normalizeSrc(src)
        if (cleaned.isEmpty()) return null

        // Exact file name
        candidates.firstOrNull { it.fileName.equals(cleaned, ignoreCase = true) }?.let { return it }

        // Stored as "{index}_{name}" from MmsPartStore / import
        candidates.firstOrNull {
            val bare = stripIndexPrefix(it.fileName)
            bare.equals(cleaned, ignoreCase = true)
        }?.let { return it }

        // Ends-with path segment
        candidates.firstOrNull {
            it.fileName.endsWith(cleaned, ignoreCase = true) ||
                stripIndexPrefix(it.fileName).endsWith(cleaned, ignoreCase = true)
        }?.let { return it }

        // Content-ID style often appears without extension while file has one
        candidates.firstOrNull {
            val bare = stripIndexPrefix(it.fileName).substringBeforeLast('.')
            bare.equals(cleaned.substringBeforeLast('.'), ignoreCase = true) ||
                bare.equals(cleaned, ignoreCase = true)
        }?.let { return it }

        // Digit-only / short token contained in name
        if (cleaned.length >= 3) {
            candidates.firstOrNull {
                stripIndexPrefix(it.fileName).contains(cleaned, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    private fun resolveElement(ref: SmilRef, att: Attachment): SmilResolvedElement {
        val kind = when {
            ref.kind != SmilMediaKind.REF -> ref.kind
            att.contentType.startsWith("image/", ignoreCase = true) -> SmilMediaKind.IMAGE
            att.contentType.startsWith("text/", ignoreCase = true) -> SmilMediaKind.TEXT
            att.contentType.startsWith("audio/", ignoreCase = true) -> SmilMediaKind.AUDIO
            att.contentType.startsWith("video/", ignoreCase = true) -> SmilMediaKind.VIDEO
            else -> SmilMediaKind.REF
        }
        return when (kind) {
            SmilMediaKind.IMAGE -> SmilResolvedElement.Image(att)
            SmilMediaKind.TEXT -> SmilResolvedElement.TextPart(att)
            SmilMediaKind.AUDIO -> SmilResolvedElement.Audio(att)
            SmilMediaKind.VIDEO -> SmilResolvedElement.Video(att)
            SmilMediaKind.REF -> SmilResolvedElement.Generic(att)
        }
    }

    /** Strip cid:, angle brackets, and path prefixes. */
    fun normalizeSrc(src: String): String {
        var s = src.trim()
        if (s.startsWith("cid:", ignoreCase = true)) {
            s = s.substring(4)
        }
        s = s.trim().trim('<', '>', '"', '\'')
        // Drop path segments: "http://x/y.jpg" or "files/y.jpg" → last component
        if ('/' in s) s = s.substringAfterLast('/')
        if ('\\' in s) s = s.substringAfterLast('\\')
        return s.trim()
    }

    private fun stripIndexPrefix(fileName: String): String {
        // "0_image.jpg" or "12_part.bin"
        val m = Regex("""^\d+_(.+)$""").matchEntire(fileName) ?: return fileName
        return m.groupValues[1]
    }
}

data class SmilPresentation(
    val slides: List<SmilSlide>,
    /** Media parts not referenced by SMIL (still shown after slides). */
    val extras: List<Attachment>,
    val smilAttachmentIds: Set<Long>,
)

data class SmilSlide(
    val durationMs: Long?,
    val elements: List<SmilResolvedElement>,
)

sealed class SmilResolvedElement {
    abstract val attachment: Attachment

    data class Image(override val attachment: Attachment) : SmilResolvedElement()
    data class TextPart(override val attachment: Attachment) : SmilResolvedElement()
    data class Audio(override val attachment: Attachment) : SmilResolvedElement()
    data class Video(override val attachment: Attachment) : SmilResolvedElement()
    data class Generic(override val attachment: Attachment) : SmilResolvedElement()
}
