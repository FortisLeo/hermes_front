package com.rishitgoklani.hermes_front_mobile.ui.voice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingNote
import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** "04:12" or "1:02:03". */
internal fun elapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = s % 3600 / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

internal fun meetingLine(s: MeetingStatus, now: Long): String = when {
    s.summarising -> "Writing notes for ${s.title}…"
    s.problem.isNotEmpty() -> "Recording paused: ${s.problem}"
    else -> "● Recording ${s.title}  ${elapsed(now - s.startedAt)}  ${s.words} words"
}

/** Always on screen while a meeting is recorded, so nobody forgets: elapsed time and Stop. */
@Composable
fun MeetingChip(status: StateFlow<MeetingStatus?>, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val current by status.collectAsState()
    val s = current ?: return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.startedAt) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    Surface(modifier.widthIn(max = 380.dp), shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.errorContainer) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(meetingLine(s, now), Modifier.weight(1f, fill = false).padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            if (!s.summarising) TextButton(onClick = onStop, Modifier.heightIn(min = 48.dp)) { Text("Stop") }
        }
    }
}

/** Saved meetings: start a new one, open one to read it, share or delete it. */
@Composable
fun MeetingsScreen(notes: Flow<List<MeetingNote>>, status: StateFlow<MeetingStatus?>, onStart: (String) -> Unit, onShare: (String) -> Unit, onDelete: (String) -> Unit, modifier: Modifier = Modifier) {
    val list by notes.collectAsState(emptyList())
    val current by status.collectAsState()
    var open by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<MeetingNote?>(null) }
    Column(modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Tell everyone before you record. Speech is transcribed on this phone and no audio is saved. The summary is written by Gemini from the transcript.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { onStart("Meeting") }, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = current == null) { Text(if (current == null) "Start meeting notes" else "Recording…") }
        if (list.isEmpty()) Text("No meetings yet.", Modifier.padding(top = 16.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { n ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.clickable(onClickLabel = if (open == n.id) "Close" else "Open") { open = if (open == n.id) null else n.id }.padding(12.dp)) {
                        Text(n.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                        Text("${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(n.startedAt))} · ${elapsed(n.durationMs)} · ${n.actions.size} action items", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (open == n.id) {
                            SelectionContainer { Text(n.asText().substringAfter("\n").trim(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium) }
                            Row { TextButton(onClick = { onShare(n.asText()) }, Modifier.heightIn(min = 48.dp)) { Text("Share") }; TextButton(onClick = { removing = n }, Modifier.heightIn(min = 48.dp)) { Text("Delete") } }
                        }
                    }
                }
            }
        }
    }
    removing?.let { n -> AlertDialog(onDismissRequest = { removing = null }, title = { Text("Delete ${n.title}?") }, text = { Text("The transcript and notes are removed from this phone.") },
        confirmButton = { TextButton(onClick = { onDelete(n.id); removing = null }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }) }
}
