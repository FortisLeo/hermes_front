package com.rishitgoklani.hermes_front_mobile.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rishitgoklani.hermes_front_mobile.domain.root.RootStatus
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessItem
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessState
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessStatus

class PhoneSetupActions(val onAllow: (AccessItem) -> Unit = {}, val onAppInfo: () -> Unit = {}, val onRecheckRoot: () -> Unit = {})

@Composable
fun PhoneSetupScreen(state: PhoneSetupUiState, actions: PhoneSetupActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) { PhoneSetupList(state, actions) }
}

/** The list without its own scrolling, so the introduction can show it too. */
@Composable
fun PhoneSetupList(state: PhoneSetupUiState, actions: PhoneSetupActions) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Phone setup", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text("Allow what you want the bot to do. Anything you skip is refused with a plain explanation.", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(rootLine(state), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = actions.onRecheckRoot, Modifier.heightIn(min = 48.dp), enabled = !state.checkingRoot) { Text("Check again") }
        }
        state.items.forEach { AccessRow(it, actions.onAllow) }
        Text("Greyed out in Android settings? Apps installed outside a store need \"Allow restricted settings\" first: open the app info page, then the menu in its corner.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = actions.onAppInfo, Modifier.heightIn(min = 48.dp)) { Text("Open app info") }
        if (state.message.isNotBlank()) Text(state.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    }
}

internal fun rootLine(state: PhoneSetupUiState): String = when {
    state.checkingRoot || state.root == RootStatus.Unknown -> "Checking for root…"
    state.root == RootStatus.Rooted -> "This phone is rooted: all tools are available."
    else -> "This phone is not rooted. That is fine: the shell tool is off and a few tools do less."
}

@Composable
private fun AccessRow(status: AccessStatus, onAllow: (AccessItem) -> Unit) {
    val granted = status.state == AccessState.Granted
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
            Text("${status.item.title}: ${if (granted) "on" else "off"}", style = MaterialTheme.typography.titleSmall)
            Text(status.item.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!granted) OutlinedButton(onClick = { onAllow(status.item) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Allow ${status.item.title}" }) { Text("Allow") }
    }
}
