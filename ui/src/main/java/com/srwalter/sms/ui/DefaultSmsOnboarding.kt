package com.srwalter.sms.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun DefaultSmsOnboarding(
    onRequestDefault: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Set srw-sms as your default SMS app",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag("onboarding_title"),
            )
            Text(
                text = "Android requires a default SMS handler to send and receive messages. " +
                    "Permissions are requested after you grant the default role.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 16.dp),
            )
            Button(
                onClick = onRequestDefault,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("request_default_sms"),
            ) {
                Text("Continue")
            }
        }
    }
}

@Composable
fun NotDefaultBanner(
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "srw-sms is not the default SMS app",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Button(onClick = onRestore, modifier = Modifier.padding(top = 8.dp)) {
                Text("Restore default")
            }
        }
    }
}
