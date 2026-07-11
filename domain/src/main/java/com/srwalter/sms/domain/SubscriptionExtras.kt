package com.srwalter.sms.domain

/**
 * Subscription ID extraction order (PLAN.md) — pure helper for unit tests.
 * [extras] maps extra name → Int value when present.
 */
object SubscriptionExtras {
    const val INVALID = -1

    fun extractSubscriptionId(
        extras: Map<String, Int>,
        defaultSmsSubscriptionId: Int = INVALID,
    ): Int {
        extras["subscription"]?.takeIf { it != INVALID }?.let { return it }
        extras["android.telephony.extra.SUBSCRIPTION_INDEX"]?.takeIf { it != INVALID }?.let { return it }
        extras["android.telephony.extra.SUBSCRIPTION_INDEX".lowercase()] // no-op guard
        // SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX value is the same string on API 29+
        extras["android.telephony.SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX"]
            ?.takeIf { it != INVALID }
            ?.let { return it }
        // Common constant value
        extras["subscription_index"]?.takeIf { it != INVALID }?.let { return it }
        return defaultSmsSubscriptionId
    }
}
