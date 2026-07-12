package com.srwalter.sms.common

/**
 * Phone/address normalization for conversation threading and outbound send.
 *
 * Goal: `5022656502` and `+15022656502` (and `1-502-265-6502`) map to the same key
 * so they share one conversation. Short codes and alphanumeric senders are left intact
 * for *inbound* identity; outbound send only accepts dialable numbers / short codes.
 *
 * Default region is NANP (`1`) — suitable for US/Canada personal SMS apps.
 */
object PhoneNormalize {
    private val NON_DIALABLE = Regex("[^0-9+]")
    private val RECIPIENT_SEPARATORS = Regex("[,;\\n\\r]+")

    /**
     * Canonical form for comparison / thread keys.
     * Phones → E.164-like `+` + digits (e.g. `+15022656502`).
     * Short codes (3–6 digits, no leading +) → digits only.
     * Alphanumeric senders → trimmed original.
     */
    fun normalize(address: String, defaultCountryDigits: String = "1"): String {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return trimmed

        // Alphanumeric sender (e.g. "AMAZON") — keep as-is
        if (trimmed.any { it.isLetter() }) {
            return trimmed
        }

        val hasPlus = trimmed.startsWith("+")
        val digitOnly = trimmed.filter { it.isDigit() }
        if (digitOnly.isEmpty()) {
            return NON_DIALABLE.replace(trimmed, "").ifEmpty { trimmed }
        }

        // Short codes: 3–6 digits, not written as +E.164
        if (!hasPlus && digitOnly.length in 3..6) {
            return digitOnly
        }

        // NANP: 10-digit national → +1XXXXXXXXXX
        if (digitOnly.length == 10 && defaultCountryDigits == "1") {
            return "+1$digitOnly"
        }

        // 11-digit starting with country code 1
        if (digitOnly.length == 11 && digitOnly.startsWith("1")) {
            return "+$digitOnly"
        }

        // Already international (+...) or long enough to treat as country+national
        if (hasPlus || digitOnly.length > 10) {
            return "+$digitOnly"
        }

        // Other 10-digit (non-US default region): prepend default country
        if (digitOnly.length == 10 && defaultCountryDigits.isNotEmpty()) {
            return "+$defaultCountryDigits$digitOnly"
        }

        return if (hasPlus) "+$digitOnly" else digitOnly
    }

    /**
     * Whether [address] is acceptable as an outbound SMS/MMS destination after normalize.
     * Accepts short codes (3–6 digits) and E.164-ish numbers (7–15 digits).
     * Rejects empty, letters-only names, and nonsense digit strings.
     */
    fun isValidOutbound(address: String, defaultCountryDigits: String = "1"): Boolean {
        val n = normalize(address, defaultCountryDigits)
        if (n.isEmpty()) return false
        // Names / alphanumeric tokens are not dialable destinations
        if (n.any { it.isLetter() }) return false
        val digits = n.filter { it.isDigit() }
        if (digits.isEmpty()) return false
        // Short codes (carrier services)
        if (!n.startsWith("+") && digits.length in 3..6 && digits == n) return true
        // ITU E.164 max 15 digits; require at least 7 for national/local-ish
        if (digits.length in 7..15) return true
        return false
    }

    /**
     * Normalize for dialing, or null if not a valid outbound destination.
     */
    fun normalizeOutbound(address: String, defaultCountryDigits: String = "1"): String? {
        val n = normalize(address.trim(), defaultCountryDigits)
        return n.takeIf { isValidOutbound(it, defaultCountryDigits) }
    }

    /**
     * Split a free-form To field, normalize, validate, and dedupe.
     * Invalid tokens are reported in [RecipientValidation.invalid] (original text).
     */
    fun parseRecipientsForSend(
        raw: String,
        defaultCountryDigits: String = "1",
    ): RecipientValidation {
        val tokens = raw
            .split(RECIPIENT_SEPARATORS)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return validateRecipients(tokens, defaultCountryDigits)
    }

    fun validateRecipients(
        recipients: Collection<String>,
        defaultCountryDigits: String = "1",
    ): RecipientValidation {
        val valid = ArrayList<String>()
        val invalid = ArrayList<String>()
        val seen = HashSet<String>()
        for (raw in recipients) {
            val token = raw.trim()
            if (token.isEmpty()) continue
            val n = normalizeOutbound(token, defaultCountryDigits)
            if (n == null) {
                invalid += token
            } else if (seen.add(n)) {
                valid += n
            }
        }
        return RecipientValidation(valid = valid, invalid = invalid)
    }

    fun normalizedAddressKey(
        addresses: Collection<String>,
        defaultCountryDigits: String = "1",
    ): String =
        addresses
            .map { normalize(it, defaultCountryDigits) }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .joinToString("\u001F")

    /** True if both addresses normalize to the same canonical key. */
    fun sameAddress(a: String, b: String, defaultCountryDigits: String = "1"): Boolean =
        normalize(a, defaultCountryDigits) == normalize(b, defaultCountryDigits)
}

/** Result of outbound recipient parsing. */
data class RecipientValidation(
    val valid: List<String>,
    val invalid: List<String>,
) {
    val ok: Boolean get() = valid.isNotEmpty() && invalid.isEmpty()

    fun errorMessage(): String? = when {
        valid.isEmpty() && invalid.isEmpty() -> "Add at least one recipient"
        valid.isEmpty() -> "Invalid recipient${if (invalid.size > 1) "s" else ""}: ${invalid.joinToString(", ")}"
        invalid.isNotEmpty() -> "Invalid recipient${if (invalid.size > 1) "s" else ""}: ${invalid.joinToString(", ")}"
        else -> null
    }
}
