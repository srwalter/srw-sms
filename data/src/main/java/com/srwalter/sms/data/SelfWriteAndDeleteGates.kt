package com.srwalter.sms.data

import com.srwalter.sms.common.ElapsedClock
import com.srwalter.sms.common.SystemElapsedClock
import com.srwalter.sms.data.db.PendingProviderDeleteEntity
import com.srwalter.sms.data.db.SelfWriteLogEntity
import com.srwalter.sms.data.db.SrwSmsDatabase

/**
 * Observer/import gates for dual-write echo suppression and delete resurrection prevention.
 */
class ProviderWriteGates(
    private val db: SrwSmsDatabase,
    private val clock: ElapsedClock = SystemElapsedClock,
    private val selfWriteTtlMs: Long = 5 * 60 * 1000L,
) {
    suspend fun logSelfWrite(providerUri: String, providerId: Long, op: String) {
        db.selfWriteLogDao().insert(
            SelfWriteLogEntity(
                provider_uri = providerUri,
                provider_id = providerId,
                op = op,
                created_elapsed = clock.elapsedMillis(),
            ),
        )
        purgeExpired()
    }

    suspend fun shouldSkipProviderId(providerId: Long): Boolean {
        purgeExpired()
        val minElapsed = clock.elapsedMillis() - selfWriteTtlMs
        if (db.selfWriteLogDao().countRecent(providerId, minElapsed) > 0) return true
        if (db.pendingDeleteDao().contains(providerId) > 0) return true
        return false
    }

    suspend fun recordPendingDelete(providerId: Long, roomMessageId: Long?) {
        db.pendingDeleteDao().upsert(
            PendingProviderDeleteEntity(
                provider_id = providerId,
                room_message_id = roomMessageId,
                enqueued_at = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun clearPendingDelete(providerId: Long) {
        db.pendingDeleteDao().remove(providerId)
    }

    private suspend fun purgeExpired() {
        val before = clock.elapsedMillis() - selfWriteTtlMs
        db.selfWriteLogDao().purgeOlderThan(before)
    }
}
