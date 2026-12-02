package com.rishitgoklani.hermes_front_mobile.domain.meeting

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** What the recorder is doing now; null when idle. */
data class MeetingStatus(val title: String, val startedAt: Long, val words: Int = 0, val summarising: Boolean = false, val problem: String = "")

/**
 * Use case: take notes of a meeting. It takes the microphone (after a short pause so a spoken "recording now" is not part of the notes),
 * transcribes until stopped, saves the transcript as it grows, then summarises it into notes and action items.
 * Saying "stop recording" or "end the meeting notes" stops it too, since the assistant is not listening meanwhile.
 */
class MeetingRecorder(
    private val transcriber: ContinuousTranscriber,
    private val store: MeetingStore,
    private val model: TextModel,
    private val mic: MicOwner,
    private val scope: CoroutineScope,
    private val announce: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val startDelayMs: Long = 5_000,
    private val maxMs: Long = 2 * 60 * 60_000L,
    private val newId: () -> String = { java.util.UUID.randomUUID().toString().take(8) },
) {
    private val _status = MutableStateFlow<MeetingStatus?>(null)
    val status: StateFlow<MeetingStatus?> = _status
    private val lock = Mutex()
    private var job: Job? = null
    private var note: MeetingNote? = null

    val recording: Boolean get() = _status.value?.summarising == false

    /** False when a meeting is already being recorded or summarised. */
    @Synchronized fun start(title: String): Boolean {
        if (_status.value != null) return false
        val n = MeetingNote(newId(), title.trim().ifEmpty { "Meeting" }, clock())
        note = n
        _status.value = MeetingStatus(n.title, n.startedAt)
        job = scope.launch {
            delay(startDelayMs)
            mic.acquire()
            val timedOut = withTimeoutOrNull(maxMs) { listen(); false } == null
            if (timedOut) scope.launch { stop() }
        }
        return true
    }

    private suspend fun listen() {
        var failures = 0
        var unsaved = 0
        while (true) {
            try {
                transcriber.phrases().collect { phrase ->
                    failures = 0
                    val said = phrase.trim()
                    if (said.isEmpty()) return@collect
                    if (STOP.containsMatchIn(said)) throw StopSpoken()
                    val n = note?.let { it.copy(transcript = if (it.transcript.isEmpty()) said else it.transcript + "\n" + said) } ?: return@collect
                    note = n
                    _status.value = _status.value?.copy(words = n.transcript.split(Regex("\\s+")).size, problem = "")
                    if (++unsaved >= SAVE_EVERY) { unsaved = 0; store.save(n.copy(durationMs = clock() - n.startedAt)) }
                }
                return
            } catch (e: StopSpoken) {
                scope.launch { stop() }; return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The microphone can be taken for a moment (a call, another app): keep trying rather than losing the meeting.
                _status.value = _status.value?.copy(problem = e.message ?: "microphone unavailable")
                if (++failures > MAX_RETRIES) { scope.launch { stop() }; return }
                delay(1_000L * failures)
            }
        }
    }

    /** Ends the recording, writes the summary and saves the notes; null when nothing was being recorded or nothing was heard. */
    suspend fun stop(summarise: Boolean = true): MeetingNote? = lock.withLock {
        if (_status.value == null) return null
        job?.cancelAndJoin(); job = null
        mic.release()
        var n = note?.let { it.copy(durationMs = clock() - it.startedAt) }
        note = null
        if (n == null || n.transcript.isBlank()) { _status.value = null; announce("I did not catch anything, so there are no meeting notes."); return null }
        store.save(n)
        var failed = ""
        if (summarise) {
            _status.value = _status.value?.copy(summarising = true)
            try {
                val s = MeetingSummary.parse(model.complete(MeetingSummary.prompt(n.transcript)))
                n = n.copy(summary = s.summary, actions = s.actions)
                store.save(n)
            } catch (e: CancellationException) {
                _status.value = null; throw e
            } catch (e: Exception) {
                failed = " I could not write a summary: ${e.message ?: "no connection"}. The transcript is saved."
            }
        }
        _status.value = null
        announce(if (failed.isNotEmpty() || !summarise) "Meeting notes saved.$failed" else "Your notes for ${n.title} are ready, with ${n.actions.size} action ${if (n.actions.size == 1) "item" else "items"}.")
        n
    }

    private class StopSpoken : Exception()

    companion object {
        private val STOP = Regex("(?i)\\b(stop (the )?recording|stop (the )?meeting notes|end (the )?meeting notes)\\b")
        private const val SAVE_EVERY = 5
        private const val MAX_RETRIES = 8
    }
}
