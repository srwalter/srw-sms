package com.srwalter.sms.common

/** Monotonic elapsed clock for rate limits and classify budgets (not wall clock). */
fun interface ElapsedClock {
    fun elapsedMillis(): Long
}

object SystemElapsedClock : ElapsedClock {
    override fun elapsedMillis(): Long = System.nanoTime() / 1_000_000L
}

/** Mutable clock for tests. */
class FakeElapsedClock(private var now: Long = 0L) : ElapsedClock {
    override fun elapsedMillis(): Long = now

    fun advance(deltaMs: Long) {
        now += deltaMs
    }

    fun set(ms: Long) {
        now = ms
    }
}
