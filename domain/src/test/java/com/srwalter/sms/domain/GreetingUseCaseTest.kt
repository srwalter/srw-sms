package com.srwalter.sms.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class GreetingUseCaseTest {
    @Test
    fun greeting_returnsSkeletonMessage() {
        val useCase = GreetingUseCase()
        assertEquals("Hello from srw-sms", useCase.greeting())
    }
}
