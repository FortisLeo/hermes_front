package com.rishitgoklani.hermes_front_mobile.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.rishitgoklani.hermes_front_mobile.domain.BotState

/** Starter prompts shown while the conversation is empty; each one is a phone action Hermes can do. */
internal val CHAT_SUGGESTIONS = listOf("What's my battery level?", "Set a 5 minute timer", "What's on my calendar today?", "Turn on the flashlight", "Read my latest notifications")

/** What the status line says for each bot state (null: nothing to show). */
internal fun chatStatus(state: ChatUiState): String? = when (state.bot) {
    BotState.Thinking -> "Hermes is thinking…"
    BotState.Speaking -> "Hermes is replying…"
    BotState.Working -> "Hermes is working on it…"
    BotState.Error -> "Hermes could not answer"
    else -> null
}

/** Text chat with Hermes: bubbles that follow the newest reply, starter suggestions, Stop while a reply streams and Retry after a failure. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(state: ChatUiState, onSend: (String) -> Unit, modifier: Modifier = Modifier, onStop: () -> Unit = {}, onRetry: () -> Unit = {}) {
    var input by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val last = state.messages.lastOrNull()
    // Follow the conversation: a new message or a growing reply scrolls to the bottom.
    LaunchedEffect(state.messages.size, last?.text?.length) { if (state.messages.isNotEmpty()) list.animateScrollToItem(state.messages.lastIndex) }
    fun submit() { if (input.isNotBlank() && !state.busy) { onSend(input); input = "" } }

    Column(modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        chatStatus(state)?.let { Text(it, Modifier.padding(bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        state.error?.let { err ->
            Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.errorContainer) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(err, Modifier.weight(1f).padding(vertical = 10.dp).semantics { liveRegion = LiveRegionMode.Assertive }, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                    if (state.canRetry) TextButton(onClick = onRetry, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Send the last message again" }) { Text("Retry") }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.messages.isEmpty()) EmptyChat(onPick = { if (!state.busy) onSend(it) })
            else LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.messages, key = { it.id }) { m -> Bubble(m.fromUser, m.text, typing = !m.fromUser && m.text.isEmpty() && m == last && state.busy) }
            }
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Message Hermes") }, maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit() }))
            if (state.busy) OutlinedButton(onClick = onStop, Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Stop the reply" }) { Text("Stop") }
            else Button(onClick = ::submit, enabled = input.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Send") }
        }
    }
}

@Composable
private fun Bubble(fromUser: Boolean, text: String, typing: Boolean) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(
            Modifier.widthIn(max = 320.dp).semantics(mergeDescendants = true) { contentDescription = (if (fromUser) "You said: " else "Hermes said: ") + text.ifEmpty { "typing" } },
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = if (fromUser) 18.dp else 4.dp, bottomEnd = if (fromUser) 4.dp else 18.dp),
            color = if (fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        ) {
            SelectionContainer {
                Text(if (typing) "…" else text.ifEmpty { "…" }, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge,
                    color = if (fromUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyChat(onPick: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Ask Hermes anything", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        Text("It can use your phone for you. Try one of these:", Modifier.padding(top = 4.dp, bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CHAT_SUGGESTIONS.forEach { s -> SuggestionChip(onClick = { onPick(s) }, label = { Text(s) }, modifier = Modifier.heightIn(min = 48.dp)) }
        }
    }
}
