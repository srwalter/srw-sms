package com.srwalter.sms.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
    onScanReactions: () -> Unit = {},
    reactionScanResult: String? = null,
    reactionScanBusy: Boolean = false,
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
                text = "Reactions",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 24.dp),
            )
            Text(
                text = "Scan existing messages for reaction SMS (Liked/Loved/Reacted …) " +
                    "and attach emojis to the original bubbles. " +
                    "v6→v7 migration does this once automatically; re-run only if needed.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp),
            )
            Button(
                onClick = onScanReactions,
                enabled = !reactionScanBusy,
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .testTag("diag_scan_reactions"),
            ) {
                Text(if (reactionScanBusy) "Scanning…" else "Scan for reactions")
            }
            reactionScanResult?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .testTag("diag_scan_reactions_result"),
                )
            }

            Text(
                text = "Privacy: network access is used only to transfer MMS through your " +
                    "mobile carrier when MMS is enabled. No analytics or message upload.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                text = "MMS: notification, download, send, import, and SMIL presentation are active.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}
