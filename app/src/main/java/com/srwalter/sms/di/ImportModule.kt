package com.srwalter.sms.di

import android.content.Context
import com.srwalter.sms.data.ImportDepsHolder
import com.srwalter.sms.data.SmsImportHelper
import com.srwalter.sms.data.SpamReclassifyWorker
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.DownloadMmsUseCase
import com.srwalter.sms.domain.ports.MmsDownloadResult
import com.srwalter.sms.telephony.mms.MmsDownloadWorker
import com.srwalter.sms.ui.HistoryImportGateway
import com.srwalter.sms.ui.MmsDownloadGateway
import com.srwalter.sms.ui.SpamReclassifyGateway
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object ImportModule {

    @Provides
    @Singleton
    fun provideHistoryImportGateway(
        @ApplicationContext context: Context,
        db: SrwSmsDatabase,
    ): HistoryImportGateway = object : HistoryImportGateway {
        override fun startImport(maxMessages: Int?) {
            SmsImportHelper.enqueue(context, maxMessages = maxMessages)
        }

        override suspend fun isImportPromptDone(): Boolean {
            val helper = ImportDepsHolder.deps?.helper ?: return false
            return helper.isImportPromptDone(db)
        }

        override suspend fun markImportPromptDone() {
            ImportDepsHolder.deps?.helper?.markImportPromptDone(db)
                ?: db.appMetaDao().put(
                    com.srwalter.sms.data.db.AppMetaEntity(
                        SmsImportHelper.META_IMPORT_PROMPT_DONE,
                        "1",
                    ),
                )
        }
    }

    @Provides
    @Singleton
    fun provideSpamReclassifyGateway(
        @ApplicationContext context: Context,
    ): SpamReclassifyGateway = object : SpamReclassifyGateway {
        override fun enqueueReclassify() {
            SpamReclassifyWorker.enqueue(context)
        }
    }

    @Provides
    @Singleton
    fun provideMmsDownloadGateway(
        @ApplicationContext context: Context,
        downloadMmsUseCase: DownloadMmsUseCase,
    ): MmsDownloadGateway = object : MmsDownloadGateway {
        override fun enqueueDownload(pendingId: Long, force: Boolean) {
            MmsDownloadWorker.enqueue(context, pendingId, force = force)
        }

        override fun enqueueDownloads(pendingIds: List<Long>) {
            MmsDownloadWorker.enqueueAllPending(context, pendingIds)
        }

        override suspend fun downloadNow(pendingId: Long, force: Boolean): String {
            return when (val r = downloadMmsUseCase.download(pendingId, force = force)) {
                is MmsDownloadResult.Ok ->
                    if (r.localPath.isNotBlank()) "Downloaded" else "Already downloaded"
                is MmsDownloadResult.WaitingForMobileData ->
                    "Need mobile data: ${r.detail}"
                is MmsDownloadResult.NeedsUserConfirm ->
                    "Needs confirmation: ${r.detail}"
                is MmsDownloadResult.Failed ->
                    "Failed: ${r.detail}"
            }
        }
    }
}
