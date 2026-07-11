package com.srwalter.sms

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.srwalter.sms.domain.GreetingUseCase
import com.srwalter.sms.ui.HomeScreen
import com.srwalter.sms.ui.theme.SrwSmsTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var greetingUseCase: GreetingUseCase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SrwSmsTheme {
                HomeScreen(message = greetingUseCase.greeting())
            }
        }
    }
}
