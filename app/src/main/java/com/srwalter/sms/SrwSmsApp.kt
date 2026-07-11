package com.srwalter.sms

import android.app.Application
import com.srwalter.sms.domain.DownloadMmsUseCase
import com.srwalter.sms.telephony.mms.MmsDownloadDeps
import com.srwalter.sms.telephony.mms.MmsDownloadDepsHolder
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class SrwSmsApp : Application() {

    @Inject lateinit var downloadMmsUseCase: DownloadMmsUseCase

    override fun onCreate() {
        super.onCreate()
        MmsDownloadDepsHolder.deps = MmsDownloadDeps(downloadMmsUseCase)
    }
}
