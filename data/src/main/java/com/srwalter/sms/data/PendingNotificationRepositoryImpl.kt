package com.srwalter.sms.data

import com.srwalter.sms.data.db.PendingNotificationEntity
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.ports.PendingNotification
import com.srwalter.sms.domain.ports.PendingNotificationRepository

class PendingNotificationRepositoryImpl(
    private val db: SrwSmsDatabase,
) : PendingNotificationRepository {

    override suspend fun enqueue(threadId: Long, folderName: String): Long =
        db.pendingNotificationDao().insert(
            PendingNotificationEntity(
                thread_id = threadId,
                folder_name = folderName,
                enqueued_at_elapsed_ms = System.nanoTime() / 1_000_000L,
            ),
        )

    override suspend fun getAll(): List<PendingNotification> =
        db.pendingNotificationDao().getAll().map { e ->
            PendingNotification(
                id = e.id,
                threadId = e.thread_id,
                folderName = e.folder_name,
            )
        }

    override suspend fun deleteByIds(ids: List<Long>) {
        if (ids.isNotEmpty()) {
            db.pendingNotificationDao().deleteByIds(ids)
        }
    }
}
