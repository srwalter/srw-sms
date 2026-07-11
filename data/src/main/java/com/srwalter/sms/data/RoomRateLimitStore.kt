package com.srwalter.sms.data

import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.ports.RateLimitStore

class RoomRateLimitStore(
    private val db: SrwSmsDatabase,
) : RateLimitStore {
    override suspend fun tryAcquire(key: String, minIntervalMs: Long, nowElapsedMs: Long): Boolean =
        db.rateStateDao().tryAcquire(key, minIntervalMs, nowElapsedMs)

    override suspend fun lastAlertElapsed(key: String): Long? =
        db.rateStateDao().get(key)?.last_alert_elapsed_ms
}
