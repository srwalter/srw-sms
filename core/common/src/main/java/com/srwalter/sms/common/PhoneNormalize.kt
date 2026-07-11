package com.srwalter.sms.common

/**
 * Phone/address normalization for conversation threading.
 *
 * Goal: `5022656502` and `+15022656502` (and `1-502-265-6502`) map to the same key
 * so they share one conversation. Short codes and alphanumeric senders are left intact.
 *
 * Default region is NANP (`1`) — suitable for US/Canada personal SMS apps.
 */
object PhoneNormalize {
    private val NON_DIALABLE = Regex("[^0-9+]")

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
