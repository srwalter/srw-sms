package com.srwalter.sms.di

import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.telephony.SendResult
import com.srwalter.sms.telephony.SmsSender
import com.srwalter.sms.ui.SmsSendGateway
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SmsGatewayModule {

    @Provides
    @Singleton
    fun provideSmsSendGateway(
        smsSender: SmsSender,
        telephonySmsWriter: TelephonySmsWriter,
    ): SmsSendGateway = object : SmsSendGateway {
        override fun segmentCount(body: String, subscriptionId: Int): Int =
            smsSender.segmentCount(body, subscriptionId)

        override suspend fun sendText(
            address: String,
            body: String,
            subscriptionId: Int,
            messageId: Long,
        ): Result<Int> = when (val r = smsSender.sendText(address, body, subscriptionId, messageId)) {
            is SendResult.Queued -> Result.success(r.parts)
            is SendResult.Failed -> Result.failure(IllegalStateException(r.reason))
        }

        override suspend fun insertSentProvider(
            address: String,
            body: String,
            timestamp: Long,
            subscriptionId: Int,
        ): Pair<Long?, Long?> {
            val res = telephonySmsWriter.insertSent(address, body, timestamp, subscriptionId)
            return res.providerSmsId to res.providerThreadId
        }
    }
}
