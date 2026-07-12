package com.srwalter.sms

import androidx.compose.ui.Modifier

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.srwalter.sms.data.ImportDeps
import com.srwalter.sms.data.ImportDepsHolder
import com.srwalter.sms.data.ProviderWriteGates
import com.srwalter.sms.data.ReclassifyDeps
import com.srwalter.sms.data.ReclassifyDepsHolder
import com.srwalter.sms.data.ReconcileDeps
import com.srwalter.sms.data.ReconcileDepsHolder
import com.srwalter.sms.data.ReconcileWorker
import com.srwalter.sms.data.SmsImportHelper
import com.srwalter.sms.data.SpamReclassifyHelper
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.SmsRoleController
import com.srwalter.sms.telephony.SystemNotifier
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
    @Inject lateinit var spamClassifier: SpamClassifier
    @Inject lateinit var mmsPduParser: com.srwalter.sms.domain.ports.MmsPduParser
    @Inject lateinit var mmsPartFileWriter: com.srwalter.sms.domain.ports.MmsPartFileWriter

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var contactRefresh: ContactRefreshCoordinator? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* results ignored — degraded modes ok */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ImportDepsHolder.deps = ImportDeps(
            helper = SmsImportHelper(
                this,
                messageRepository,
                contactRepository,
                gates,
                selfNumbers = { com.srwalter.sms.telephony.SelfPhoneNumbers.collect(this) },
            ),
            db = db,
        )
        ReclassifyDepsHolder.deps = ReclassifyDeps(
            helper = SpamReclassifyHelper(db, spamClassifier),
        )
        ReconcileDepsHolder.deps = ReconcileDeps(
            db = db,
            messageRepository = messageRepository,
        )
        contactRefresh = ContactRefreshCoordinator(contactRepository, messageRepository).also {
            it.start()
        }
        activityScope.launch {
            runCatching { messageRepository.rekeyAndMergeDuplicateThreads() }
            // Re-parse saved RetrieveConf PDUs for messages stuck on "(attachment)"
            try {
                val n = com.srwalter.sms.telephony.mms.MmsPduRepair(
                    this@MainActivity,
                    messageRepository,
                    mmsPduParser,
                    mmsPartFileWriter,
                ).repairPlaceholderMessages()
                android.util.Log.i("MainActivity", "MMS placeholder repair: $n fixed")
            } catch (t: Throwable) {
                android.util.Log.e("MainActivity", "MMS placeholder repair failed", t)
            }
            // Re-link all thread participants (incl. group) → Contacts folder when known
            runCatching {
                val n = messageRepository.refreshContactLinks { addr ->
                    contactRepository.resolve(addr)
                }
                android.util.Log.i("MainActivity", "contact refresh updated $n threads")
            }
            // Idempotent: mark reaction SMS that predate columns / missed migration backfill
            runCatching {
                val n = messageRepository.backfillReactionsFromBodies()
                if (n > 0) android.util.Log.i("MainActivity", "reaction backfill marked $n messages")
            }
            // PR16: opportunistic reconcile + orphan GC
            runCatching { ReconcileWorker.enqueue(this@MainActivity) }
        }

        val deepLinkThreadId = intent.threadIdExtra()

        enableEdgeToEdge()
        setContent {
            SrwSmsTheme {
                DefaultSmsGate(
                    isDefault = smsRoleController.isDefaultSms(),
                    requestRoleIntent = { smsRoleController.createRequestRoleIntent() as Intent? },
                    onRefreshDefault = { smsRoleController.isDefaultSms() },
                    sendToAddress = intent?.data?.schemeSpecificPart,
                    initialThreadId = deepLinkThreadId,
                    onBecameDefault = { requestRuntimePermissions() },
                )
            }
        }
        if (smsRoleController.isDefaultSms()) {
            requestRuntimePermissions()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE,
            // On GrapheneOS / some privacy ROMs, INTERNET is a runtime "Network" permission.
            // Without it, MMS HTTP fails with socket EPERM.
            Manifest.permission.INTERNET,
        )
        if (Build.VERSION.SDK_INT >= 33) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    companion object {
        fun Intent.threadIdExtra(): Long? {
            if (action == SystemNotifier.ACTION_OPEN_THREAD || hasExtra(SystemNotifier.EXTRA_THREAD_ID)) {
                val id = getLongExtra(SystemNotifier.EXTRA_THREAD_ID, -1L)
                return id.takeIf { it > 0 }
            }
            return null
        }
    }
}

@Composable
private fun DefaultSmsGate(
    isDefault: Boolean,
    requestRoleIntent: () -> Intent?,
    onRefreshDefault: () -> Boolean,
    sendToAddress: String?,
    initialThreadId: Long?,
    onBecameDefault: () -> Unit,
) {
    var defaultHeld by remember { mutableStateOf(isDefault) }
    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        val now = onRefreshDefault()
        defaultHeld = now
        if (now) onBecameDefault()
    }

    if (!defaultHeld) {
        DefaultSmsOnboarding(
            onRequestDefault = {
                requestRoleIntent()?.let { roleLauncher.launch(it) }
            },
        )
    } else {
        Column(modifier = Modifier.fillMaxSize()) {
            SrwSmsAppNav(
                initialAddress = sendToAddress,
                initialThreadId = initialThreadId,
                onRequestDefaultSms = {
                    requestRoleIntent()?.let { roleLauncher.launch(it) }
                },
                onRequestPermissions = onBecameDefault,
            )
        }
    }
}
