package com.srwalter.sms.domain.ports

import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import kotlinx.coroutines.flow.Flow

interface MmsPendingRepository {
    suspend fun insert(pending: MmsPending): Long

    suspend fun findByTransactionId(transactionId: String): MmsPending?

    suspend fun findByContentLocation(url: String): MmsPending?

    fun observeAll(): Flow<List<MmsPending>>

    fun observePendingCount(): Flow<Int>

    suspend fun updateStatus(id: Long, status: MmsPendingStatus, detail: String? = null)

    suspend fun listByStatus(status: MmsPendingStatus): List<MmsPending>
}

interface MmsFeatureFlags {
    fun isMmsEnabled(): Boolean

    suspend fun setMmsEnabled(enabled: Boolean)

    fun observeMmsEnabled(): Flow<Boolean>
}

data class ParsedMmsNotification(
    val transactionId: String,
    val contentLocation: String,
    val fromAddress: String?,
    val subject: String?,
    val expiryEpochMs: Long?,
    val sizeBytes: Long?,
    val rawPduSha256: String,
)
