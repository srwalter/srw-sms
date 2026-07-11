package com.srwalter.sms.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

data class DiagnosticsSnapshot(
    val isDefaultSms: Boolean,
    val threadCountHint: String = "",
    val importRunning: Boolean = false,
    val lastImportCount: Int = 0,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    snapshot: DiagnosticsSnapshot,
    onRequestDefaultSms: () -> Unit,
    onRequestPermissions: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Diagnostics") },
                navigationIcon = {
                    Button(onClick = onBack) { Text("Back") }
                },
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
                .testTag("diagnostics"),
        ) {
            Text("Default SMS app: ${if (snapshot.isDefaultSms) "yes" else "no"}")
            if (!snapshot.isDefaultSms) {
                Button(
                    onClick = onRequestDefaultSms,
                    modifier = Modifier.padding(top = 8.dp).testTag("diag_request_default"),
                ) {
                    Text("Set as default SMS app")
                }
            }
            Button(
                onClick = onRequestPermissions,
                modifier = Modifier.padding(top = 8.dp).testTag("diag_permissions"),
            ) {
                Text("Request runtime permissions")
            }
            Text(
                text = "Import running: ${snapshot.importRunning}",
                modifier = Modifier.padding(top = 16.dp),
            )
            Text("Last import batch: ${snapshot.lastImportCount} messages")
Text(
                text = "Privacy: network access is used only to transfer MMS through your " +
                    "mobile carrier when MMS is enabled. No analytics or message upload.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                text = "MMS: notification ingest (PR12). Download/send arrives in later PRs.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}
