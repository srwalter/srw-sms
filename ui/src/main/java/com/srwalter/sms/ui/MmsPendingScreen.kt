package com.srwalter.sms.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MmsPendingScreen(
    viewModel: MessagingViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val enabled by viewModel.mmsEnabled.collectAsState()
    val pending by viewModel.mmsPending.collectAsState()
    val inFlight by viewModel.mmsDownloadInFlight.collectAsState()
    val feedback by viewModel.mmsDownloadFeedback.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MMS") },
                navigationIcon = {
                    Button(onClick = onBack) { Text("Back") }
                },
            )
        },
        modifier = modifier.testTag("mms_pending_screen"),
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize(),
        ) {
            Text(
                text = "Network access is used only to transfer MMS through your mobile carrier. " +
                    "No analytics or message upload. Downloads need: (1) Network/Internet permission " +
                    "for this app, (2) mobile data, (3) VPN off.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Enable MMS retrieve", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (enabled) {
                            "Incoming MMS is downloaded over mobile data when available."
                        } else {
                            "Incoming MMS notifications are stored as disabled until you enable this."
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = viewModel::setMmsEnabled,
                    modifier = Modifier.testTag("mms_enabled_switch"),
                )
            }
            if (pending.any { it.status == MmsPendingStatus.WAITING_FOR_MOBILE_DATA }) {
                Text(
                    text = "Some messages need mobile data (Wi‑Fi alone is often not enough for MMS). " +
                        "Turn on cellular data and tap Download.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .testTag("mms_mobile_data_cta"),
                )
            }
            feedback?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .testTag("mms_download_feedback"),
                )
            }
            Text(
                text = "Pending MMS (${pending.size})",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 20.dp, bottom = 8.dp),
            )
            if (pending.isEmpty()) {
                Text(
                    text = "No MMS notifications received yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("mms_pending_empty"),
                )
            } else {
                LazyColumn(modifier = Modifier.testTag("mms_pending_list")) {
                    items(pending, key = { it.id }) { item ->
                        MmsPendingRow(
                            item = item,
                            mmsEnabled = enabled,
                            downloading = item.id in inFlight ||
                                item.status == MmsPendingStatus.DOWNLOADING,
                            onDownload = { viewModel.requestMmsDownload(item.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MmsPendingRow(
    item: MmsPending,
    mmsEnabled: Boolean,
    downloading: Boolean,
    onDownload: () -> Unit,
) {
    val whenText = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        .format(Date(item.receivedAtEpochMs))
    // Always allow retry except fully ingested downloads (message already in a thread).
    val fullyDone = item.status == MmsPendingStatus.DOWNLOADED && item.messageId != null
    val canDownload = mmsEnabled && !fullyDone && !downloading
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag("mms_pending_${item.id}"),
    ) {
        Text(
            text = item.fromAddress ?: "(unknown sender)",
            style = MaterialTheme.typography.titleSmall,
        )
        item.subject?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            text = statusLabel(item),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        if (item.status == MmsPendingStatus.DOWNLOADED) {
            Text(
                text = if (item.messageId != null) {
                    "In conversation (message #${item.messageId})"
                } else {
                    "File saved — tap Download to finish importing into the conversation"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = whenText,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = item.contentLocation.take(80) + if (item.contentLocation.length > 80) "…" else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (downloading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("mms_download_progress_${item.id}"),
            )
            Text(
                text = "Downloading… (needs mobile data; may take up to 2 minutes)",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        } else if (canDownload) {
            OutlinedButton(
                onClick = onDownload,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .testTag("mms_download_${item.id}"),
            ) {
                Text(
                    when (item.status) {
                        MmsPendingStatus.FAILED -> "Retry download"
                        MmsPendingStatus.DOWNLOADED -> "Finish import"
                        else -> "Download"
                    },
                )
            }
        } else if (!mmsEnabled) {
            Text(
                text = "Enable MMS retrieve above to download",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

private fun statusLabel(item: MmsPending): String {
    val base = when (item.status) {
        MmsPendingStatus.PENDING -> "Pending download"
        MmsPendingStatus.WAITING_FOR_MOBILE_DATA -> "Waiting for mobile data"
        MmsPendingStatus.DOWNLOADING -> "Downloading"
        MmsPendingStatus.DOWNLOADED -> "Downloaded"
        MmsPendingStatus.FAILED -> "Failed"
        MmsPendingStatus.DISABLED -> "Disabled (enable MMS above)"
    }
    val detail = item.statusDetail?.takeIf { it.isNotBlank() }
    val attempts = if (item.attemptCount > 0) " · attempts ${item.attemptCount}" else ""
    return listOfNotNull(base, detail).joinToString(" — ") + attempts
}
