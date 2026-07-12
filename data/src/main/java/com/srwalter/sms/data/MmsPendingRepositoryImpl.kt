package com.srwalter.sms.data

import com.srwalter.sms.data.db.MmsPendingEntity
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class MmsPendingRepositoryImpl(
    private val db: SrwSmsDatabase,
) : MmsPendingRepository {

    private val dao = db.mmsPendingDao()

    override suspend fun insert(pending: MmsPending): Long =
        dao.insert(pending.toEntity())

    override suspend fun findByTransactionId(transactionId: String): MmsPending? =
        dao.findByTransactionId(transactionId)?.toModel()

    override suspend fun findByContentLocation(url: String): MmsPending? =
        dao.findByContentLocation(url)?.toModel()

    override fun observeAll(): Flow<List<MmsPending>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    override fun observeIncomplete(): Flow<List<MmsPending>> =
        dao.observeIncomplete().map { list -> list.map { it.toModel() } }

    override fun observePendingCount(): Flow<Int> = dao.observeActiveCount()

    override suspend fun updateStatus(id: Long, status: MmsPendingStatus, detail: String?) {
        dao.updateStatus(id, status.name, detail)
    }

    override suspend fun listByStatus(status: MmsPendingStatus): List<MmsPending> =
        dao.listByStatus(status.name).map { it.toModel() }

    override suspend fun getById(id: Long): MmsPending? =
        dao.getById(id)?.toModel()

    override suspend fun markDownloading(id: Long) {
        dao.incrementAttempts(id)
        dao.updateStatus(id, MmsPendingStatus.DOWNLOADING.name, null)
    }

    override suspend fun markDownloadResult(
        id: Long,
        status: MmsPendingStatus,
        detail: String?,
        localPath: String?,
        attempts: Int,
        messageId: Long?,
    ) {
        dao.updateDownloadResult(id, status.name, detail, localPath, attempts, messageId)
    }

    override suspend fun delete(id: Long) {
        dao.delete(id)
    }

    private fun MmsPending.toEntity() = MmsPendingEntity(
        id = id,
        transaction_id = transactionId,
        content_location = contentLocation,
        from_address = fromAddress,
        subject = subject,
        expiry_epoch_ms = expiryEpochMs,
        size_bytes = sizeBytes,
        subscription_id = subscriptionId,
        status = status.name,
        status_detail = statusDetail,
        received_at_epoch_ms = receivedAtEpochMs,
        raw_pdu_sha256 = rawPduSha256,
        local_path = localPath,
        attempt_count = attemptCount,
        message_id = messageId,
    )

    private fun MmsPendingEntity.toModel() = MmsPending(
        id = id,
        transactionId = transaction_id,
        contentLocation = content_location,
        fromAddress = from_address,
        subject = subject,
        expiryEpochMs = expiry_epoch_ms,
        sizeBytes = size_bytes,
        subscriptionId = subscription_id,
        status = runCatching { MmsPendingStatus.valueOf(status) }.getOrDefault(MmsPendingStatus.PENDING),
        statusDetail = status_detail,
        receivedAtEpochMs = received_at_epoch_ms,
        rawPduSha256 = raw_pdu_sha256,
        localPath = local_path,
        attemptCount = attempt_count,
        messageId = message_id,
    )
}
