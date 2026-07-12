package com.srwalter.sms.domain

import com.srwalter.sms.model.AttachmentDraft

/**
 * Outbound MMS size clamps (PLAN KD-21 / PR15).
 */
object MmsSizeLimits {
    const val MAX_TOTAL_BYTES = 1 * 1024 * 1024 // 1 MB
    const val MAX_PART_BYTES = 1 * 1024 * 1024

    data class CheckResult(val ok: Boolean, val reason: String? = null, val totalBytes: Long = 0)

    fun check(parts: List<AttachmentDraft>, bodyBytes: Int = 0): CheckResult {
        var total = bodyBytes.toLong().coerceAtLeast(0)
        for (p in parts) {
            if (p.sizeBytes > MAX_PART_BYTES) {
                return CheckResult(false, "part_too_large:${p.fileName}:${p.sizeBytes}", total)
            }
            total += p.sizeBytes
        }
        if (total > MAX_TOTAL_BYTES) {
            return CheckResult(false, "total_too_large:$total", total)
        }
        return CheckResult(true, totalBytes = total)
    }

    /** True when this send must use MMS (attachments or multi-recipient). */
    fun requiresMms(recipients: List<String>, parts: List<AttachmentDraft>): Boolean =
        parts.isNotEmpty() || recipients.size > 1
}
