package com.rishitgoklani.hermes_front_mobile.ui.voice

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTask
import kotlinx.coroutines.flow.StateFlow

/** The task the chip shows: the newest one still running or waiting for the user. */
internal fun chipTask(tasks: List<HermesTask>): HermesTask? = tasks.lastOrNull { it.active }

/** "Hermes is working" with its latest step and a cancel action; nothing when no task is active. */
@Composable
fun HermesTaskChip(tasks: StateFlow<List<HermesTask>>, onCancel: (String) -> Unit, modifier: Modifier = Modifier) {
    val list by tasks.collectAsState()
    val task = chipTask(list) ?: return
    Surface(modifier.widthIn(max = 340.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(task.label(), Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { onCancel(task.id) }, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Cancel the Hermes task" }) { Text("Cancel") }
        }
    }
}
