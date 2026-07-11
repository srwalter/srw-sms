package com.srwalter.sms.common

/**
 * Lightweight address normalization without Android framework.
 * Short codes / alphanumeric senders kept as-is (trimmed).
 */
object PhoneNormalize {
    private val DIGITS = Regex("[^0-9+]")

    fun normalize(address: String, defaultCountryDigits: String = "1"): String {
        val trimmed = address.trim()
        if (trimmed.isEmpty()) return trimmed
        // Alphanumeric or pure short-code style: keep if it has letters
        if (trimmed.any { it.isLetter() }) {
            return trimmed
        }
        val digits = DIGITS.replace(trimmed, "")
        if (digits.isEmpty()) return trimmed
        // Short codes (typically 3–6 digits) — keep as-is
        if (digits.length in 3..6 && !trimmed.startsWith("+")) {
            return digits
        }
        return if (digits.startsWith("+")) digits else digits
    }

    fun normalizedAddressKey(addresses: Collection<String>): String =
        addresses
            .map { normalize(it) }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .joinToString("\u001F")
}
