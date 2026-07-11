package com.srwalter.sms.di

import com.srwalter.sms.domain.GreetingUseCase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideGreetingUseCase(): GreetingUseCase = GreetingUseCase()
}
