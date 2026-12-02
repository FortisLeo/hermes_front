package com.rishitgoklani.hermes_front_mobile.ui.connect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.rishitgoklani.hermes_front_mobile.domain.remote.CheckOutcome

class ConnectHermesActions(
    val onHermesUrl: (String) -> Unit = {}, val onApiKey: (String) -> Unit = {}, val onRelayUrl: (String) -> Unit = {}, val onToken: (String) -> Unit = {},
    val onRelayEnabled: (Boolean) -> Unit = {}, val onAllowPrivateCleartext: (Boolean) -> Unit = {}, val onPairing: (String) -> Unit = {},
    val onApplyPairing: () -> Unit = {}, val onTest: () -> Unit = {}, val onSave: () -> Unit = {},
)

@Composable
fun ConnectHermesScreen(state: ConnectHermesUiState, a: ConnectHermesActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Hermes on your computer or server", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text("The phone connects out to your machine, so it works behind a home router or on mobile data. See docs/guides/remote-hermes.md.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Field(state.pairing, a.onPairing, "Pairing string (optional)", secret = true)
        OutlinedButton(onClick = a.onApplyPairing, Modifier.heightIn(min = 48.dp), enabled = state.pairing.isNotBlank()) { Text("Fill in from pairing string") }

        Field(state.hermesUrl, a.onHermesUrl, "Hermes URL (https://…)", url = true)
        Field(state.apiKey, a.onApiKey, "API key", secret = true)
        Toggle("Let Hermes use this phone", "Keeps a connection to the relay open and serves the phone's tools over it. The kill switch applies.", state.relayEnabled, a.onRelayEnabled)
        Field(state.relayUrl, a.onRelayUrl, "Relay URL (wss://…)", url = true)
        Field(state.token, a.onToken, "Bridge token", secret = true)
        Toggle("Allow unencrypted private network", "Permits http:// and ws:// to private IP addresses only. Anyone on that network can then read your key and token. Leave off unless the network or VPN already encrypts.", state.allowPrivateCleartext, a.onAllowPrivateCleartext)

        Text("Relay: ${state.link.describe()}", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = a.onTest, Modifier.heightIn(min = 48.dp), enabled = !state.testing) { Text(if (state.testing) "Testing…" else "Test connection") }
            Button(onClick = a.onSave, Modifier.heightIn(min = 48.dp)) { Text("Save") }
        }
        if (state.message.isNotBlank()) Text(state.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        state.results.forEach { line ->
            Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text("${line.title}: ${label(line.outcome)}", style = MaterialTheme.typography.titleSmall, color = if (line.outcome == CheckOutcome.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                Text(line.detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun label(o: CheckOutcome) = when (o) { CheckOutcome.Passed -> "works"; CheckOutcome.Failed -> "failed"; CheckOutcome.Warning -> "check this"; CheckOutcome.Skipped -> "not tested" }

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false, url: Boolean = false) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else if (url) KeyboardType.Uri else KeyboardType.Text, autoCorrectEnabled = false),
    )
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) { Text(title); Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Switch(checked = on, onCheckedChange = onChange)
    }
}
