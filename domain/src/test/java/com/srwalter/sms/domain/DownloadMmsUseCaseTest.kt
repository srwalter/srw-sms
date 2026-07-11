package com.srwalter.sms.domain

import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadMmsUseCaseTest {

    @Test
    fun failsWhenFeatureDisabledUnlessForced() = runBlocking {
        val repo = FakePendingRepo(
            MmsPending(
                id = 1,
                transactionId = "t1",
                contentLocation = "http://mmsc.example/m/1",
                fromAddress = "+15551212",
                subject = null,
                expiryEpochMs = null,
                sizeBytes = null,
                subscriptionId = 1,
                status = MmsPendingStatus.PENDING,
                receivedAtEpochMs = 1L,
            ),
        )
        val transport = FakeTransport(MmsDownloadResult.Ok(byteArrayOf(1, 2), "/tmp/x"))
        val useCase = DownloadMmsUseCase(repo, transport, FakeFlags(enabled = false))

        val blocked = useCase.download(1, force = false)
        assertTrue(blocked is MmsDownloadResult.Failed)
        assertEquals("mms_feature_disabled", (blocked as MmsDownloadResult.Failed).detail)

        val ok = useCase.download(1, force = true)
        assertTrue(ok is MmsDownloadResult.Ok)
        assertEquals(MmsPendingStatus.DOWNLOADED, repo.getById(1)!!.status)
    }

    @Test
    fun marksWaitingForMobileData() = runBlocking {
        val repo = FakePendingRepo(
            MmsPending(
                id = 2,
                transactionId = "t2",
                contentLocation = "http://mmsc.example/m/2",
                fromAddress = null,
                subject = null,
                expiryEpochMs = null,
                sizeBytes = null,
                subscriptionId = -1,
                status = MmsPendingStatus.PENDING,
                receivedAtEpochMs = 1L,
            ),
        )
        val transport = FakeTransport(MmsDownloadResult.WaitingForMobileData("no_mms_network"))
        val useCase = DownloadMmsUseCase(repo, transport, FakeFlags(true))

        val r = useCase.download(2)
        assertTrue(r is MmsDownloadResult.WaitingForMobileData)
        assertEquals(MmsPendingStatus.WAITING_FOR_MOBILE_DATA, repo.getById(2)!!.status)
    }

    @Test
    fun expiresWithoutCallingTransport() = runBlocking {
        val repo = FakePendingRepo(
            MmsPending(
                id = 3,
                transactionId = "t3",
                contentLocation = "http://mmsc.example/m/3",
                fromAddress = null,
                subject = null,
                expiryEpochMs = 1L,
                sizeBytes = null,
                subscriptionId = -1,
                status = MmsPendingStatus.PENDING,
                receivedAtEpochMs = 1L,
            ),
        )
        val transport = FakeTransport(MmsDownloadResult.Ok(byteArrayOf(), "/x")).also { it.calls = 0 }
        val useCase = DownloadMmsUseCase(repo, transport, FakeFlags(true))

        val r = useCase.download(3)
        assertTrue(r is MmsDownloadResult.Failed)
        assertEquals("expired", (r as MmsDownloadResult.Failed).detail)
        assertEquals(0, transport.calls)
        assertEquals(MmsPendingStatus.FAILED, repo.getById(3)!!.status)
    }

    @Test
    fun retryableFailureKeepsPendingUntilMaxAttempts() = runBlocking {
        val repo = FakePendingRepo(
            MmsPending(
                id = 4,
                transactionId = "t4",
                contentLocation = "http://mmsc.example/m/4",
                fromAddress = null,
                subject = null,
                expiryEpochMs = null,
                sizeBytes = null,
                subscriptionId = -1,
                status = MmsPendingStatus.PENDING,
                receivedAtEpochMs = 1L,
                attemptCount = 0,
            ),
        )
        val transport = FakeTransport(MmsDownloadResult.Failed("http_500", retryable = true))
        val useCase = DownloadMmsUseCase(repo, transport, FakeFlags(true), maxAttempts = 2)

        useCase.download(4)
        assertEquals(MmsPendingStatus.PENDING, repo.getById(4)!!.status)
        assertEquals(1, repo.getById(4)!!.attemptCount)

        useCase.download(4)
        assertEquals(MmsPendingStatus.FAILED, repo.getById(4)!!.status)
        assertEquals(2, repo.getById(4)!!.attemptCount)
    }

    private class FakeFlags(private val enabled: Boolean) : MmsFeatureFlags {
        override fun isMmsEnabled(): Boolean = enabled
        override suspend fun setMmsEnabled(enabled: Boolean) = Unit
        override fun observeMmsEnabled(): Flow<Boolean> = flowOf(enabled)
    }

    private class FakeTransport(
        private val result: MmsDownloadResult,
    ) : MmsTransport {
        var calls = 0
        override suspend fun download(pending: MmsPending): MmsDownloadResult {
            calls++
            return result
        }
    }

    private class FakePendingRepo(initial: MmsPending) : MmsPendingRepository {
        private val store = mutableMapOf(initial.id to initial)

        override suspend fun insert(pending: MmsPending): Long = pending.id
        override suspend fun findByTransactionId(transactionId: String): MmsPending? = null
        override suspend fun findByContentLocation(url: String): MmsPending? = null
        override fun observeAll(): Flow<List<MmsPending>> = MutableStateFlow(store.values.toList())
        override fun observePendingCount(): Flow<Int> = flowOf(store.size)
        override suspend fun updateStatus(id: Long, status: MmsPendingStatus, detail: String?) {
            store[id] = store.getValue(id).copy(status = status, statusDetail = detail)
        }
        override suspend fun listByStatus(status: MmsPendingStatus): List<MmsPending> =
            store.values.filter { it.status == status }
        override suspend fun getById(id: Long): MmsPending? = store[id]
        override suspend fun markDownloading(id: Long) {
            val cur = store.getValue(id)
            store[id] = cur.copy(
                status = MmsPendingStatus.DOWNLOADING,
                attemptCount = cur.attemptCount + 1,
            )
        }
        override suspend fun markDownloadResult(
            id: Long,
            status: MmsPendingStatus,
            detail: String?,
            localPath: String?,
            attempts: Int,
        ) {
            store[id] = store.getValue(id).copy(
                status = status,
                statusDetail = detail,
                localPath = localPath,
                attemptCount = attempts,
            )
        }
    }
}
