package com.srwalter.sms

import android.app.Application
import com.srwalter.sms.domain.DownloadMmsUseCase
import com.srwalter.sms.telephony.PendingNotificationCoordinator
import com.srwalter.sms.telephony.PendingNotificationCoordinatorHolder
import com.srwalter.sms.telephony.mms.MmsDownloadDeps
import com.srwalter.sms.telephony.mms.MmsDownloadDepsHolder
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class SrwSmsApp : Application() {

    @Inject lateinit var downloadMmsUseCase: DownloadMmsUseCase
    @Inject lateinit var pendingNotifCoordinator: PendingNotificationCoordinator

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        MmsDownloadDepsHolder.deps = MmsDownloadDeps(downloadMmsUseCase)
        PendingNotificationCoordinatorHolder.coordinator = pendingNotifCoordinator

        // Cold-start safety: if the process was killed while notifications were queued,
        // process them immediately (alarm may have been lost).
        appScope.launch {
            try {
                val stillPending = pendingNotifCoordinator.processPending()
                if (stillPending) {
                    pendingNotifCoordinator.scheduleAlarm()
                }
            } catch (t: Throwable) {
                // Non-fatal — normal processing will handle it next alarm cycle.
            }
        }
    }
}
