package com.srwalter.sms

import androidx.compose.ui.Modifier

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.srwalter.sms.domain.GreetingUseCase
import com.srwalter.sms.domain.ports.SmsRoleController
import com.srwalter.sms.ui.DefaultSmsOnboarding
import com.srwalter.sms.ui.HomeScreen
import com.srwalter.sms.ui.NotDefaultBanner
import com.srwalter.sms.ui.theme.SrwSmsTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var greetingUseCase: GreetingUseCase

    @Inject
    lateinit var smsRoleController: SmsRoleController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SrwSmsTheme {
                DefaultSmsGate(
                    isDefault = smsRoleController.isDefaultSms(),
                    requestRoleIntent = { smsRoleController.createRequestRoleIntent() as Intent? },
                    onRefreshDefault = { smsRoleController.isDefaultSms() },
                    homeMessage = greetingUseCase.greeting(),
                    sendToAddress = intent?.data?.schemeSpecificPart,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}

@Composable
private fun DefaultSmsGate(
    isDefault: Boolean,
    requestRoleIntent: () -> Intent?,
    onRefreshDefault: () -> Boolean,
    homeMessage: String,
    sendToAddress: String?,
) {
    var defaultHeld by remember { mutableStateOf(isDefault) }
    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        defaultHeld = onRefreshDefault()
    }

    if (!defaultHeld) {
        DefaultSmsOnboarding(
            onRequestDefault = {
                val intent = requestRoleIntent()
                if (intent != null) {
                    roleLauncher.launch(intent)
                }
            },
        )
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!onRefreshDefault()) {
                NotDefaultBanner(onRestore = {
                    requestRoleIntent()?.let { roleLauncher.launch(it) }
                })
            }
            val message = if (sendToAddress.isNullOrBlank()) {
                homeMessage
            } else {
                "$homeMessage\nCompose: $sendToAddress"
            }
            HomeScreen(message = message)
        }
    }
}
