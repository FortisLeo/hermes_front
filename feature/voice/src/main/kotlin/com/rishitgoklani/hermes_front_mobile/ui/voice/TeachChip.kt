package com.rishitgoklani.hermes_front_mobile.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rishitgoklani.hermes_front_mobile.domain.macro.Lesson
import kotlinx.coroutines.flow.StateFlow

/** One line saying how far the lesson is, and why anything was left out. */
internal fun lessonSummary(l: Lesson): String = listOf("Learning \"${l.name}\": ${l.steps.size} ${if (l.steps.size == 1) "step" else "steps"}").plus(l.notes).joinToString("\n")

/** While the user is showing a task: what has been learned, with Save and Discard. Nothing otherwise. */
@Composable
fun TeachChip(lesson: StateFlow<Lesson?>, onSave: () -> Unit, onDiscard: () -> Unit, modifier: Modifier = Modifier) {
    val current by lesson.collectAsState()
    val l = current ?: return
    Surface(modifier.widthIn(max = 360.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
        Column(Modifier.padding(start = 16.dp, top = 10.dp, end = 8.dp)) {
            Text(lessonSummary(l), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onSave, Modifier.heightIn(min = 48.dp), enabled = l.steps.isNotEmpty()) { Text("Save") }
                TextButton(onClick = onDiscard, Modifier.heightIn(min = 48.dp)) { Text("Discard") }
            }
        }
    }
}

/** Asks what the task is called before teaching starts. */
@Composable
fun TeachDialog(onStart: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Teach a task") },
        text = { Column { Text("Name it, then do it once on your phone. Come back and tap Save. Passwords and payments are never learned.", style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(name, { name = it.take(60) }, Modifier.padding(top = 8.dp), placeholder = { Text("e.g. check my train") }, singleLine = true) } },
        confirmButton = { TextButton(onClick = { onStart(name); onDismiss() }, enabled = name.isNotBlank()) { Text("Start") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
