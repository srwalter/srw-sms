package com.srwalter.sms.di

import android.content.Context
import com.srwalter.sms.data.ProviderWriteGates
import com.srwalter.sms.MainActivity
import com.srwalter.sms.domain.DownloadMmsUseCase
import com.srwalter.sms.domain.IngestDownloadedMmsUseCase
import com.srwalter.sms.domain.IngestMmsNotificationUseCase
import com.srwalter.sms.domain.IngestSmsUseCase
import com.srwalter.sms.domain.MarkReadUseCase
import com.srwalter.sms.domain.NotificationPolicyEngine
import com.srwalter.sms.domain.SendMmsUseCase
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsAckSender
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsPartFileWriter
import com.srwalter.sms.domain.ports.MmsPduParser
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.MmsTransport
import com.srwalter.sms.domain.ports.NotificationPrefsRepository
import com.srwalter.sms.domain.ports.Notifier
import com.srwalter.sms.domain.ports.PendingNotificationRepository
import com.srwalter.sms.domain.ports.RateLimitStore
import com.srwalter.sms.domain.ports.SmsRoleController
import com.srwalter.sms.domain.ports.SpamRuleRepository
import com.srwalter.sms.domain.ports.TelephonyMmsWriter
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import com.srwalter.sms.telephony.ContactRepositoryImpl
import com.srwalter.sms.telephony.PendingNotificationCoordinator
import com.srwalter.sms.telephony.SmsRoleControllerImpl
import com.srwalter.sms.telephony.SmsSender
import com.srwalter.sms.telephony.SystemNotifier
import com.srwalter.sms.telephony.TelephonySmsWriterImpl
import com.srwalter.sms.telephony.mms.MmsAckSenderImpl
import com.srwalter.sms.telephony.mms.MmsPartFileWriterImpl
import com.srwalter.sms.telephony.mms.MmsTransportImpl
import com.srwalter.sms.telephony.mms.RetrieveConfParser
import com.srwalter.sms.telephony.mms.TelephonyMmsWriterImpl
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
    fun provideNotificationPolicyEngine(
        rateLimitStore: RateLimitStore,
        prefs: NotificationPrefsRepository,
    ): NotificationPolicyEngine {
        val engine = NotificationPolicyEngine(rateLimitStore)
        runBlocking {
            engine.replaceConfigs(prefs.getConfigs())
        }
        return engine
    }

    @Provides
    @Singleton
    fun providePendingNotificationCoordinator(
        @ApplicationContext context: Context,
        pendingRepo: PendingNotificationRepository,
        messageRepository: MessageRepository,
        policyEngine: NotificationPolicyEngine,
    ): PendingNotificationCoordinator =
        PendingNotificationCoordinator(
            context = context,
            repository = pendingRepo,
            messageRepository = messageRepository,
            policyEngine = policyEngine,
            launchIntentFactory = { threadId ->
                android.content.Intent(context, MainActivity::class.java).apply {
                    action = SystemNotifier.ACTION_OPEN_THREAD
                    putExtra(SystemNotifier.EXTRA_THREAD_ID, threadId)
                    flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
            },
        )

    @Provides
    @Singleton
    fun provideNotifier(
        @ApplicationContext context: Context,
        policyEngine: NotificationPolicyEngine,
        pendingRepo: PendingNotificationRepository,
        coordinator: PendingNotificationCoordinator,
    ): Notifier = SystemNotifier(
        context = context,
        policyEngine = policyEngine,
        pendingRepo = pendingRepo,
        coordinator = coordinator,
        launchIntentFactory = { threadId ->
            android.content.Intent(context, MainActivity::class.java).apply {
                action = SystemNotifier.ACTION_OPEN_THREAD
                putExtra(SystemNotifier.EXTRA_THREAD_ID, threadId)
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        },
    )

    @Provides
    @Singleton
    fun provideSpamClassifier(rules: SpamRuleRepository): SpamClassifier {
        val classifier = SpamClassifier()
        runBlocking {
            classifier.replaceRules(rules.getEnabledRulesOrdered())
            // Seed disabled example rules once
            if (rules.getEnabledRulesOrdered().isEmpty()) {
                // examples seeded from data layer on first open if empty table
            }
        }
        return classifier
    }

    @Provides
    @Singleton
    fun provideMarkReadUseCase(
        messageRepository: MessageRepository,
        telephonySmsWriter: TelephonySmsWriter,
        notifier: Notifier,
    ): MarkReadUseCase = MarkReadUseCase(messageRepository, telephonySmsWriter, notifier)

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

    @Provides
    @Singleton
    fun provideIngestMmsNotificationUseCase(
        pendingRepository: MmsPendingRepository,
        featureFlags: MmsFeatureFlags,
    ): IngestMmsNotificationUseCase =
        IngestMmsNotificationUseCase(pendingRepository, featureFlags)

    @Provides
    @Singleton
    fun provideMmsTransport(@ApplicationContext context: Context): MmsTransport =
        MmsTransportImpl(context)

    @Provides
    @Singleton
    fun provideMmsPduParser(): MmsPduParser = RetrieveConfParser()

    @Provides
    @Singleton
    fun provideMmsPartFileWriter(@ApplicationContext context: Context): MmsPartFileWriter =
        MmsPartFileWriterImpl(context)

    @Provides
    @Singleton
    fun provideTelephonyMmsWriter(@ApplicationContext context: Context): TelephonyMmsWriter =
        TelephonyMmsWriterImpl(context)

    @Provides
    @Singleton
    fun provideMmsAckSender(@ApplicationContext context: Context): MmsAckSender =
        MmsAckSenderImpl(context)

    @Provides
    @Singleton
    fun provideIngestDownloadedMmsUseCase(
        @ApplicationContext context: Context,
        pendingRepository: MmsPendingRepository,
        messageRepository: MessageRepository,
        pduParser: MmsPduParser,
        partFileWriter: MmsPartFileWriter,
        telephonyMmsWriter: TelephonyMmsWriter,
        contactRepository: ContactRepository,
        spamClassifier: SpamClassifier,
        notifier: Notifier,
        ackSender: MmsAckSender,
        gates: ProviderWriteGates,
    ): IngestDownloadedMmsUseCase = IngestDownloadedMmsUseCase(
        pendingRepository = pendingRepository,
        messageRepository = messageRepository,
        pduParser = pduParser,
        partFileWriter = partFileWriter,
        telephonyMmsWriter = object : TelephonyMmsWriter by telephonyMmsWriter {
            override suspend fun insertInbox(
                address: String,
                subject: String?,
                body: String,
                timestampMs: Long,
                subscriptionId: Int,
                parts: List<com.srwalter.sms.model.AttachmentDraft>,
                recipients: List<String>,
            ) = telephonyMmsWriter.insertInbox(
                address, subject, body, timestampMs, subscriptionId, parts, recipients,
            ).also { result ->
                result.providerMmsId?.let { gates.logSelfWrite("content://mms/inbox", it, "INSERT") }
            }
        },
        contactRepository = contactRepository,
        spamClassifier = spamClassifier,
        notifier = notifier,
        ackSender = ackSender,
        selfNumbers = { com.srwalter.sms.telephony.SelfPhoneNumbers.collect(context) },
    )

    @Provides
    @Singleton
    fun provideDownloadMmsUseCase(
        pendingRepository: MmsPendingRepository,
        transport: MmsTransport,
        featureFlags: MmsFeatureFlags,
        ingestDownloadedMms: IngestDownloadedMmsUseCase,
    ): DownloadMmsUseCase =
        DownloadMmsUseCase(pendingRepository, transport, featureFlags, ingestDownloadedMms)

    @Provides
    @Singleton
    fun provideSendMmsUseCase(
        messageRepository: MessageRepository,
        telephonyMmsWriter: TelephonyMmsWriter,
        transport: MmsTransport,
        featureFlags: MmsFeatureFlags,
        contactRepository: ContactRepository,
    ): SendMmsUseCase =
        SendMmsUseCase(
            messageRepository,
            telephonyMmsWriter,
            transport,
            featureFlags,
            contactRepository,
        )
}
