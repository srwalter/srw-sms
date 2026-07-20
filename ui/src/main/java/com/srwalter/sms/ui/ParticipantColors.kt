package com.srwalter.sms.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import kotlin.math.abs

/**
 * Stable participant color assignment for group conversations.
 *
 * Each participant gets a deterministic accent colour based on their
 * [address] (phone number or other stable identifier). The palette is
 * designed to be distinguishable on both light and dark themes.
 *
 * Usage:
 *   val color = participantColor(senderAddress)
 *   // Apply as name text colour, avatar tint, or bubble accent strip.
 */

// 12 well-distinguishable accent colours (works on light & dark backgrounds)
private val ParticipantPalette = listOf(
    Color(0xFFE91E63), // Pink
    Color(0xFF9C27B0), // Purple
    Color(0xFF673AB7), // Deep Purple
    Color(0xFF3F51B5), // Indigo
    Color(0xFF2196F3), // Blue
    Color(0xFF03A9F4), // Light Blue
    Color(0xFF009688), // Teal
    Color(0xFF4CAF50), // Green
    Color(0xFFFF9800), // Orange
    Color(0xFFFF5722), // Deep Orange
    Color(0xFF795548), // Brown
    Color(0xFF607D8B), // Blue Grey
)

/**
 * Returns a stable accent colour for [address].
 *
 * Deterministic: same address always yields the same colour across
 * the whole app, even across restarts.
 */
fun participantColor(address: String): Color {
    val hash = abs(address.hashCode())
    return ParticipantPalette[hash % ParticipantPalette.size]
}

/**
 * Returns the first character of the best-available display name for
 * a participant, uppercased.
 */
fun participantInitial(address: String, displayName: String?): String {
    val name = displayName?.takeIf { it.isNotBlank() } ?: address
    return name.first().uppercase()
}
