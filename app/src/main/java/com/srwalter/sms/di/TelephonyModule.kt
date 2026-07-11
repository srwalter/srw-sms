package com.srwalter.sms.di

import android.content.Context
import com.srwalter.sms.data.ProviderWriteGates
import com.srwalter.sms.domain.IngestSmsUseCase
import com.srwalter.sms.domain.NotificationPolicyEngine
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.RateLimitStore
import com.srwalter.sms.domain.ports.SmsRoleController
import com.srwalter.sms.domain.ports.SpamRuleRepository
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.telephony.ContactRepositoryImpl
import com.srwalter.sms.telephony.NoOpNotifier
import com.srwalter.sms.telephony.SmsRoleControllerImpl
import com.srwalter.sms.telephony.SmsSender
import com.srwalter.sms.telephony.TelephonySmsWriterImpl
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object TelephonyModule {

    @Provides
    @Singleton
    fun provideSmsRoleController(@ApplicationContext context: Context): SmsRoleController =
        SmsRoleControllerImpl(context)

    @Provides
    @Singleton
    fun provideTelephonySmsWriter(@ApplicationContext context: Context): TelephonySmsWriter =
        TelephonySmsWriterImpl(context)

    @Provides
    @Singleton
    fun provideContactRepository(@ApplicationContext context: Context): ContactRepository =
        ContactRepositoryImpl(context)

    @Provides
    @Singleton
    fun provideSmsSender(@ApplicationContext context: Context): SmsSender =
        SmsSender(context)

    @Provides
    @Singleton
    fun provideNotifier(): Notifier = NoOpNotifier()

    @Provides
    @Singleton
    fun provideSpamClassifier(rules: SpamRuleRepository): SpamClassifier {
        val classifier = SpamClassifier()
        runBlocking {
            classifier.replaceRules(rules.getEnabledRulesOrdered())
        }
        return classifier
    }

    @Provides
    @Singleton
    fun provideNotificationPolicyEngine(rateLimitStore: RateLimitStore): NotificationPolicyEngine =
        NotificationPolicyEngine(rateLimitStore)

    @Provides
    @Singleton
    fun provideIngestSmsUseCase(
        messageRepository: MessageRepository,
        telephonySmsWriter: TelephonySmsWriter,
        contactRepository: ContactRepository,
        spamClassifier: SpamClassifier,
        notifier: Notifier,
        gates: ProviderWriteGates,
    ): IngestSmsUseCase = IngestSmsUseCase(
        messageRepository = messageRepository,
        telephonySmsWriter = object : TelephonySmsWriter by telephonySmsWriter {
            override suspend fun insertInbox(
                address: String,
                body: String,
                timestamp: Long,
                subscriptionId: Int,
            ) = telephonySmsWriter.insertInbox(address, body, timestamp, subscriptionId).also { result ->
                result.providerSmsId?.let { gates.logSelfWrite("content://sms/inbox", it, "INSERT") }
            }
        },
        contactRepository = contactRepository,
        spamClassifier = spamClassifier,
        notifier = notifier,
    )
}
