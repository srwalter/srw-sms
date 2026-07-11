package com.srwalter.sms.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import com.srwalter.sms.domain.FolderNotificationConfig
import com.srwalter.sms.domain.NotificationPolicyEngine
import com.srwalter.sms.model.Folder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationSettingsScreen(
    viewModel: MessagingViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val configs by viewModel.notificationConfigs.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notifications") },
                navigationIcon = {
                    Button(onClick = onBack) { Text("Back") }
                },
            )
        },
        modifier = modifier.testTag("notification_settings"),
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(16.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                text = "Choose how often each folder may sound an alert. " +
                    "Rate-limited messages can still update a quiet summary notification when enabled.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            listOf(Folder.CONTACTS, Folder.INBOX, Folder.SPAM).forEach { folder ->
                val config = configs[folder] ?: return@forEach
                FolderNotificationCard(
                    config = config,
                    onEnabledChange = { enabled ->
                        viewModel.updateNotificationConfig(config.copy(enabled = enabled))
                    },
                    onIntervalChange = { ms ->
                        viewModel.updateNotificationConfig(config.copy(minIntervalMs = ms))
                    },
                    onSummaryChange = { summary ->
                        viewModel.updateNotificationConfig(config.copy(summaryOnSuppress = summary))
                    },
                )
            }
        }
    }
}

@Composable
private fun FolderNotificationCard(
    config: FolderNotificationConfig,
    onEnabledChange: (Boolean) -> Unit,
    onIntervalChange: (Long) -> Unit,
    onSummaryChange: (Boolean) -> Unit,
) {
    val title = config.folder.name.lowercase().replaceFirstChar { it.uppercase() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("notif_folder_${config.folder.name.lowercase()}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Notify for new messages")
            Switch(
                checked = config.enabled,
                onCheckedChange = onEnabledChange,
                modifier = Modifier.testTag("notif_enabled_${config.folder.name.lowercase()}"),
            )
        }
        if (config.enabled) {
            Text(
                text = "Minimum time between alerts",
                style = MaterialTheme.typography.labelLarge,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                NotificationPolicyEngine.INTERVAL_PRESETS.chunked(2).forEach { row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        row.forEach { (label, ms) ->
                            FilterChip(
                                selected = config.minIntervalMs == ms,
                                onClick = { onIntervalChange(ms) },
                                label = { Text(label) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("notif_interval_${config.folder.name.lowercase()}_$ms"),
                            )
                        }
                        if (row.size == 1) {
                            Box(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            if (config.folder == Folder.INBOX || config.minIntervalMs > 0L) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Quiet summary when rate-limited")
                        Text(
                            text = "Update a low-priority summary instead of a full alert",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = config.summaryOnSuppress,
                        onCheckedChange = onSummaryChange,
                        modifier = Modifier.testTag(
                            "notif_summary_${config.folder.name.lowercase()}",
                        ),
                    )
                }
            }
            Text(
                text = "Current: ${NotificationPolicyEngine.intervalLabel(config.minIntervalMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
