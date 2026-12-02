package com.rishitgoklani.hermes_front_mobile.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rishitgoklani.hermes_front_mobile.domain.BotState
import com.rishitgoklani.hermes_front_mobile.domain.ChatMessage
import com.rishitgoklani.hermes_front_mobile.domain.HermesGateway
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val bot: BotState = BotState.Idle,
    val error: String? = null,
    /** The last prompt failed and can be sent again with [ChatViewModel.retry]. */
    val canRetry: Boolean = false,
) {
    /** A reply is on its way (thinking or streaming): the send button becomes Stop. */
    val busy: Boolean get() = bot == BotState.Thinking || bot == BotState.Speaking
}

/** One ViewModel for the text chat with Hermes: streams the reply into one message, can stop it, and can retry a failed prompt. */
class ChatViewModel(private val gateway: HermesGateway, private val onExpression: (com.rishitgoklani.hermes_front_mobile.domain.face.Expr) -> Unit = {}) : ViewModel() {
    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state
    private var nextId = 0L
    private var job: Job? = null
    private var lastPrompt: String? = null
    private var replyId = -1L

    fun send(text: String) {
        val prompt = text.trim()
        if (prompt.isEmpty() || job?.isActive == true) return
        lastPrompt = prompt
        val id = nextId + 1
        replyId = id
        _state.update {
            it.copy(
                messages = it.messages + ChatMessage(nextId, true, prompt) + ChatMessage(id, false, ""),
                bot = BotState.Thinking, error = null, canRetry = false,
            )
        }
        nextId += 2
        job = viewModelScope.launch {
            try {
                val tags = com.rishitgoklani.hermes_front_mobile.domain.face.TagFilter()
                fun show(segments: List<com.rishitgoklani.hermes_front_mobile.domain.face.TagFilter.Segment>) = segments.forEach { seg ->
                    when (seg) {
                        is com.rishitgoklani.hermes_front_mobile.domain.face.TagFilter.Segment.Tag -> onExpression(seg.expr)
                        is com.rishitgoklani.hermes_front_mobile.domain.face.TagFilter.Segment.Text -> _state.update { s ->
                            s.copy(bot = BotState.Speaking, messages = s.messages.map { if (it.id == id) it.copy(text = it.text + seg.text) else it })
                        }
                    }
                }
                gateway.send(prompt).collect { delta -> show(tags.feed(delta)) }
                show(tags.flush())
                _state.update { it.copy(bot = BotState.Idle) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // An empty reply bubble says nothing; the error line and Retry say it instead.
                _state.update { s -> s.copy(bot = BotState.Error, error = e.message ?: "Hermes unreachable", canRetry = true, messages = s.messages.filterNot { it.id == id && it.text.isEmpty() }) }
            }
        }
    }

    /** Stops the reply that is streaming: what arrived so far stays, an empty bubble goes. */
    fun stop() {
        val running = job ?: return
        if (!running.isActive) return
        running.cancel()
        _state.update { s -> s.copy(bot = BotState.Idle, messages = s.messages.filterNot { it.id == replyId && it.text.isEmpty() }) }
    }

    /** Sends the failed prompt again, replacing the failed exchange instead of repeating it in the list. */
    fun retry() {
        val prompt = lastPrompt ?: return
        if (!_state.value.canRetry || job?.isActive == true) return
        _state.update { s ->
            val lastUser = s.messages.indexOfLast { it.fromUser && it.text == prompt }
            s.copy(messages = if (lastUser >= 0) s.messages.subList(0, lastUser) else s.messages, canRetry = false, error = null)
        }
        send(prompt)
    }
}
