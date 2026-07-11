package com.srwalter.sms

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
import androidx.compose.ui.Modifier
import com.srwalter.sms.data.ImportDeps
import com.srwalter.sms.data.ImportDepsHolder
import com.srwalter.sms.data.ProviderWriteGates
import com.srwalter.sms.data.SmsImportHelper
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.SmsRoleController
import com.srwalter.sms.ui.DefaultSmsOnboarding
import com.srwalter.sms.ui.SrwSmsAppNav
import com.srwalter.sms.ui.theme.SrwSmsTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var smsRoleController: SmsRoleController
    @Inject lateinit var messageRepository: MessageRepository
    @Inject lateinit var contactRepository: ContactRepository
    @Inject lateinit var db: SrwSmsDatabase
    @Inject lateinit var gates: ProviderWriteGates

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ImportDepsHolder.deps = ImportDeps(
            helper = SmsImportHelper(this, messageRepository, contactRepository, gates),
            db = db,
        )
        // One-shot repair: merge threads that differ only by phone number format
        activityScope.launch {
            runCatching { messageRepository.rekeyAndMergeDuplicateThreads() }
        }
        enableEdgeToEdge()
        setContent {
            SrwSmsTheme {
                DefaultSmsGate(
                    isDefault = smsRoleController.isDefaultSms(),
                    requestRoleIntent = { smsRoleController.createRequestRoleIntent() as Intent? },
                    onRefreshDefault = { smsRoleController.isDefaultSms() },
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
                requestRoleIntent()?.let { roleLauncher.launch(it) }
            },
        )
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            SrwSmsAppNav(initialAddress = sendToAddress)
        }
    }
}
