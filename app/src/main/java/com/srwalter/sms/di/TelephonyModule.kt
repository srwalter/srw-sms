package com.srwalter.sms.di

import android.content.Context
import com.srwalter.sms.domain.ports.SmsRoleController
import com.srwalter.sms.telephony.SmsRoleControllerImpl
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object TelephonyModule {

    @Provides
    @Singleton
    fun provideSmsRoleController(@ApplicationContext context: Context): SmsRoleController =
        SmsRoleControllerImpl(context)
}
