package com.srwalter.sms.di

import android.content.Context
import com.srwalter.sms.data.MessageRepositoryImpl
import com.srwalter.sms.data.NotificationPrefsRepositoryImpl
import com.srwalter.sms.data.ProviderWriteGates
import com.srwalter.sms.data.RoomRateLimitStore
import com.srwalter.sms.data.SpamRuleRepositoryImpl
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.NotificationPrefsRepository
import com.srwalter.sms.domain.ports.RateLimitStore
import com.srwalter.sms.domain.ports.SpamRuleRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): SrwSmsDatabase =
        SrwSmsDatabase.build(context)

    @Provides
    @Singleton
    fun provideMessageRepository(db: SrwSmsDatabase): MessageRepository =
        MessageRepositoryImpl(db)

    @Provides
    @Singleton
    fun provideSpamRuleRepository(db: SrwSmsDatabase): SpamRuleRepository =
        SpamRuleRepositoryImpl(db)

    @Provides
    @Singleton
    fun provideRateLimitStore(db: SrwSmsDatabase): RateLimitStore =
        RoomRateLimitStore(db)

    @Provides
    @Singleton
    fun provideNotificationPrefsRepository(db: SrwSmsDatabase): NotificationPrefsRepository =
        NotificationPrefsRepositoryImpl(db)

    @Provides
    @Singleton
    fun provideProviderWriteGates(db: SrwSmsDatabase): ProviderWriteGates =
        ProviderWriteGates(db)
}
