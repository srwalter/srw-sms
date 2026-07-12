package com.srwalter.sms.domain

/**
 * Lightweight MMS SMIL parser (application/smil).
 *
 * Carrier SMIL is often imperfect XML; this uses resilient regex rather than a strict DOM.
 * Supports `<par>` slides with `<img>`, `<text>`, `<audio>`, `<video>`, and generic `<ref>`.
 */
object SmilParser {

    private val parBlock =
        Regex("""(?is)<par\b([^>]*)>(.*?)</par>""")
    private val mediaTag =
        Regex("""(?is)<(img|text|audio|video|ref)\b([^>/]*)(/?)>""")
    private val srcAttr =
        Regex("""(?is)\bsrc\s*=\s*["']([^"']+)["']""")
    private val regionAttr =
        Regex("""(?is)\bregion\s*=\s*["']([^"']+)["']""")
    private val typeAttr =
        Regex("""(?is)\btype\s*=\s*["']([^"']+)["']""")
    private val durAttr =
        Regex("""(?is)\bdur\s*=\s*["']?([0-9.]+)\s*(ms|s)?["']?""")

    fun parse(xml: String): SmilDocument? {
        val input = xml.trim()
        if (input.isEmpty()) return null
        // Strip XML declaration / DOCTYPE noise for matching
        val body = extractBodyInner(input) ?: input

        val pars = parBlock.findAll(body).map { m ->
            val attrs = m.groupValues[1]
            val inner = m.groupValues[2]
            SmilPar(
                durationMs = parseDurationMs(attrs),
                refs = findRefs(inner),
            )
        }.filter { it.refs.isNotEmpty() }.toList()

        if (pars.isNotEmpty()) return SmilDocument(pars)

        // Implicit single slide: media tags anywhere in the document
        val refs = findRefs(body)
        if (refs.isEmpty()) return null
        return SmilDocument(listOf(SmilPar(durationMs = null, refs = refs)))
    }

    private fun extractBodyInner(xml: String): String? {
        val m = Regex("""(?is)<body\b[^>]*>(.*)</body>""").find(xml) ?: return null
        return m.groupValues[1]
    }

    private fun findRefs(fragment: String): List<SmilRef> {
        val out = ArrayList<SmilRef>()
        for (m in mediaTag.findAll(fragment)) {
            val tag = m.groupValues[1].lowercase()
            val attrs = m.groupValues[2]
            val src = srcAttr.find(attrs)?.groupValues?.get(1)?.trim().orEmpty()
            if (src.isEmpty()) continue
            val region = regionAttr.find(attrs)?.groupValues?.get(1)
            val type = typeAttr.find(attrs)?.groupValues?.get(1)
            out += SmilRef(
                kind = kindFor(tag, type),
                src = src,
                region = region,
                typeHint = type,
            )
        }
        return out
    }

    private fun kindFor(tag: String, typeHint: String?): SmilMediaKind {
        return when (tag) {
            "img" -> SmilMediaKind.IMAGE
            "text" -> SmilMediaKind.TEXT
            "audio" -> SmilMediaKind.AUDIO
            "video" -> SmilMediaKind.VIDEO
            else -> when {
                typeHint?.startsWith("image/", ignoreCase = true) == true -> SmilMediaKind.IMAGE
                typeHint?.startsWith("text/", ignoreCase = true) == true -> SmilMediaKind.TEXT
                typeHint?.startsWith("audio/", ignoreCase = true) == true -> SmilMediaKind.AUDIO
                typeHint?.startsWith("video/", ignoreCase = true) == true -> SmilMediaKind.VIDEO
                else -> SmilMediaKind.REF
            }
        }
    }

    private fun parseDurationMs(attrs: String): Long? {
        val m = durAttr.find(attrs) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val unit = m.groupValues[2].lowercase()
        return when (unit) {
            "s" -> (value * 1000.0).toLong()
            "ms", "" -> value.toLong()
            else -> value.toLong()
        }
    }
}

data class SmilDocument(
    val pars: List<SmilPar>,
)

data class SmilPar(
    val durationMs: Long?,
    val refs: List<SmilRef>,
)

data class SmilRef(
    val kind: SmilMediaKind,
    val src: String,
    val region: String? = null,
    val typeHint: String? = null,
)

enum class SmilMediaKind {
    TEXT,
    IMAGE,
    AUDIO,
    VIDEO,
    REF,
}
