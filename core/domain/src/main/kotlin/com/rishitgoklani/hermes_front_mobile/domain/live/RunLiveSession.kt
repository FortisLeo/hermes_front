package com.rishitgoklani.hermes_front_mobile.domain.live

import com.rishitgoklani.hermes_front_mobile.domain.BotState
import com.rishitgoklani.hermes_front_mobile.domain.CameraFacing
import com.rishitgoklani.hermes_front_mobile.domain.TurnTiming
import com.rishitgoklani.hermes_front_mobile.domain.VoiceEvent
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.AuditLog
import com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiLog
import com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiSource
import com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Use case: one spoken conversation with the model over a single streaming session.
 * Microphone audio goes up, speech comes back and plays as it arrives, tool calls run on the phone, and the user can interrupt at any time.
 * Ends on silence ([LiveSettings.idleSeconds], unless started with `keepAlive`), when the model calls [END_TOOL], when the connection cannot be re-established, or when cancelled.
 * A dropped connection or a microphone that stops is retried, so a hiccup does not end the conversation. Every end records why (audit, API log) and tells the user ([notice]).
 * Emits the same [VoiceEvent]s as the Hermes turn so the face and chat UI need no changes, except [VoiceEvent.Expression]: the model sets the face itself with `face_set`.
 */
class RunLiveSession(
    private val session: LiveSession,
    private val mic: LiveAudioIn,
    private val speaker: LiveAudioOut,
    private val tools: LiveToolBridge,
    private val settings: suspend () -> LiveSettings,
    /** The system instruction; receives whether the full tool and skill set is on, so the skill index is only mentioned when it can be used. */
    private val prompt: (Boolean) -> String,
    /** Captures one JPEG from the camera for the `look` tool; null disables vision. */
    private val frame: (suspend (CameraFacing) -> ByteArray)? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val audit: AuditLog? = null,
    private val maxReconnects: Int = 4,
    private val halfDuplexTailMs: Long = 350,
    /** One entry per spoken exchange (what was heard, what was said) for the Debug screen. */
    private val log: ApiLog? = null,
    /** What the app is doing right now, one short sentence per section (face, screen, safety...); every change is sent to the model, and the latest of each section is re-sent after a reconnect. */
    private val appState: Flow<com.rishitgoklani.hermes_front_mobile.domain.appstate.StateUpdate>? = null,
    /** The voice of the face on screen (null = the Settings voice). Read when a conversation opens; [voiceChanges] reports a later avatar switch. */
    private val voice: (suspend () -> com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile?)? = null,
    private val voiceChanges: Flow<com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile?>? = null,
    /** Progress, questions and results of tasks handed to Hermes (`hermes_task`); null when delegation is off. */
    private val taskNews: com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskNews? = null,
    /** True while a delegated task runs: the conversation then stays open through silence so its result is not lost. */
    private val delegatedWork: () -> Boolean = { false },
) : LiveActivity {
    private val _active = kotlinx.coroutines.flow.MutableStateFlow(false)
    override val active: kotlinx.coroutines.flow.StateFlow<Boolean> = _active
    private val _micLevel = kotlinx.coroutines.flow.MutableStateFlow(0f)
    override val micLevel: kotlinx.coroutines.flow.StateFlow<Float> = _micLevel
    private val _notice = kotlinx.coroutines.flow.MutableStateFlow<LiveNotice?>(null)
    override val notice: kotlinx.coroutines.flow.StateFlow<LiveNotice?> = _notice
    override val speaking: kotlinx.coroutines.flow.StateFlow<Boolean> get() = speaker.playing
    /** Set by [interrupt]: the rest of the answer that is already on its way is dropped until the next turn starts. */
    @Volatile private var dropAudio = false
    override fun interrupt() { if (speaker.playing.value) { dropAudio = true; speaker.flush() } }
    private var noticeId = 0L
    private fun note(text: String) { _notice.value = LiveNotice(++noticeId, text) }

    /** [keepAlive]: a conversation the user started on purpose (tap) stays open through silence until it is stopped. */
    operator fun invoke(keepAlive: Boolean = false): Flow<VoiceEvent> = channelFlow {
        val s = settings()
        dropAudio = false   // this instance is reused: an interrupt from the last conversation must not mute the next one
        if (!s.ready) note("Gemini Live is not set up: add an API key in Settings")   // a tap on the wave must not fail silently
        require(s.ready) { "Gemini Live is not set up: add an API key in Settings" }
        val declared = tools.declarations(s.allTools) + extraDecls()
        // The base Gemini voice and the style are fixed for the conversation (a session cannot change them); the playback pitch follows the face live.
        val profile = if (s.matchAvatarVoice) voice?.invoke() else null
        speaker.setPitch(profile?.livePitch ?: 1f)
        fun config(handle: String?) = LiveConfig(s.model, profile?.liveVoice ?: s.voice, prompt(s.allTools) + com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.LiveVoiceStyle.section(profile), declared, resumeHandle = handle, allowBargeIn = !s.halfDuplex)
        val state = Turn()
        val gate = if (s.silenceGate) MicGate() else null
        val finished = CompletableDeferred<Unit>()
        var failure: Throwable? = null
        send(VoiceEvent.State(BotState.Thinking))
        coroutineScope {
            val pump = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                session.events.collect { e ->
                    try { handle(e, state, finished, ::config) } catch (c: CancellationException) { throw c } catch (t: Throwable) { failure = t; finished.complete(Unit) }
                }
            }
            try {
                session.open(config(null))
                state.openedAt = clock(); state.connected = true
                _active.value = true; _notice.value = null
                send(VoiceEvent.State(BotState.Listening))
                state.activity = clock()
                val stateJob = appState?.let { src -> launch { src.collect { u -> state.appState[u.section] = u.text; session.sendContext(stateNote(u.section, u.text)) } } }
                val taskJob = taskNews?.let { news -> launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { news.events.collect { e ->
                    state.activity = clock()
                    // Progress is a silent note; a question, an outcome or a failure is sent as text so the model speaks about it.
                    if (com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTaskTool.speak(e)) tell(e, state)
                    else if (state.connected) session.sendContext(com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTaskTool.note(e))
                } } }
                taskNews?.pending()?.forEach { tell(it, state) }   // news that arrived while the session was opening
                val voiceJob = if (s.matchAvatarVoice) voiceChanges?.let { src -> launch { src.collect { p -> speaker.setPitch(p?.livePitch ?: 1f); session.sendContext(stateNote("voice", com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.LiveVoiceStyle.note(p))) } } } else null
                val micJob = launch {
                    var silentUntil = 0L; var failures = 0
                    while (true) {
                        try {
                            mic.chunks().collect { chunk ->
                                failures = 0
                                if (s.halfDuplex) {
                                    if (speaker.playing.value) { silentUntil = clock() + halfDuplexTailMs; _micLevel.value = 0f; return@collect }
                                    if (clock() < silentUntil) { _micLevel.value = 0f; return@collect }
                                }
                                _micLevel.value = PcmLevel.mouthOpenness(PcmLevel.rms(chunk), MIC_GAIN)
                                if (gate == null) session.sendAudio(chunk) else gate.feed(chunk).let { o -> o.send.forEach(session::sendAudio); if (o.streamEnd) session.audioStreamEnd() }
                            }
                            throw java.io.IOException("microphone stopped")
                        } catch (c: CancellationException) { throw c } catch (e: Exception) {
                            // The system or another app took the microphone for a moment: wait and open it again instead of ending the conversation.
                            _micLevel.value = 0f; gate?.reset()
                            if (++failures > MAX_MIC_RETRIES) throw java.io.IOException("microphone unavailable: ${e.message}")
                            note("Microphone interrupted, reconnecting…"); delay(400L * failures)
                        }
                    }
                }
                val idleMs = s.idleSeconds * 1000L
                val watchdog = launch {
                    while (true) {
                        delay(500)
                        val quiet = !speaker.playing.value && state.pendingCalls.isEmpty() && !delegatedWork()
                        if (!keepAlive && quiet && clock() - state.activity > idleMs) {
                            state.endReason = "idle: no speech for ${s.idleSeconds} s"
                            note("Stopped listening after ${s.idleSeconds} s of silence. Say the wake word or tap the wave.")
                            finished.complete(Unit); return@launch
                        }
                    }
                }
                finished.await()
                micJob.cancel(); watchdog.cancel(); stateJob?.cancel(); taskJob?.cancel(); voiceJob?.cancel()   // hot flows never complete: without this the scope would wait for them forever
            } finally {
                // Cleanup must run even when this coroutine was cancelled (stop tap, kill switch): otherwise the socket stays open and the wave stays "active".
                withContext(NonCancellable) {
                    pump.cancel()
                    withTimeoutOrNull(2_000) { while (state.ending && speaker.playing.value) delay(100) }
                    state.entry?.let { log?.finish(it, ApiStatus.Ok) }; state.entry = null
                    _active.value = false; _micLevel.value = 0f
                    speaker.flush(); session.close()
                    val failed = failure
                    val reason = state.endReason ?: failed?.let { "error: ${it.message}" } ?: "cancelled"
                    if (failed != null) note(LiveFailure.classify(failed.message).notice)
                    log?.record(ApiSource.GeminiLive, "session ended", "", reason, if (failed != null) ApiStatus.Error else ApiStatus.Ok)
                    audit?.record("live_session", """{"turns":${state.turns},"reconnects":${state.reconnects},"end":"${reason.replace('"', '\'')}"}""", if (failed != null) "failed" else "ok")
                }
            }
        }
        failure?.let { throw it }
        send(VoiceEvent.State(BotState.Idle))
    }

    private fun stateNote(section: String, text: String) = "[app state: $section] $text"

    private fun extraDecls(): List<LiveToolDecl> = localDecls(hasCamera = frame != null)

    /** Mutable per-conversation bookkeeping, touched only from the event pump and the calls it launches. */
    private class Turn {
        val input = StringBuilder()
        var heard = false
        var speaking = false
        var lastInputAt = -1L
        var firstOutputMs = -1L
        var looked = false
        var activity = 0L
        var ending = false
        var handle: String? = null
        var reconnects = 0
        var openedAt = 0L
        var endReason: String? = null
        val appState = LinkedHashMap<String, String>()
        var turns = 0
        var entry: Long? = null
        val pendingCalls = HashMap<String, Job>()
        /** False while the connection is down: task news waits and is sent after the reconnect. */
        var connected = false
        /** Task news sent to the model but not yet spoken about. */
        val telling = ArrayList<Telling>()
    }

    private class Telling(val event: com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent, var spoken: Boolean = false)

    /** Sends [e] to the model, unless an answer is under way (text sent then cuts it off mid-sentence): it goes out when that answer ends. */
    private fun tell(e: com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent, t: Turn) {
        if (!t.connected || t.ending || t.heard || t.pendingCalls.isNotEmpty() || t.telling.any { it.event == e }) return
        t.telling += Telling(e)
        session.sendText(com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTaskTool.note(e))
    }

    private fun speakingNow(t: Turn) { t.telling.forEach { it.spoken = true } }

    /** An answer ended: news it spoke about is now told (anything else stays pending and is announced if the conversation ends first), and held news goes out. */
    private fun answered(t: Turn) {
        val done = t.telling.filter { it.spoken }
        t.telling.removeAll(done.toSet())
        done.forEach { taskNews?.heard(it.event) }
        t.heard = false
        taskNews?.pending()?.forEach { tell(it, t) }
    }

    private suspend fun ProducerScope<VoiceEvent>.handle(e: LiveEvent, t: Turn, finished: CompletableDeferred<Unit>, config: (String?) -> LiveConfig) {
        suspend fun ensureHeard() {
            if (t.heard) return
            t.heard = true; t.turns++
            val text = t.input.toString().trim()
            t.entry = log?.begin(ApiSource.GeminiLive, "turn", text.ifEmpty { "(no transcript)" })
            // The model owns the expression here (face_set, per the prompt): a keyword guess would flash a sad face at an insult the bot should be annoyed by.
            if (text.isNotEmpty()) send(VoiceEvent.Heard(text))
            send(VoiceEvent.State(BotState.Thinking))
        }
        when (e) {
            is LiveEvent.InputText -> {
                dropAudio = false
                if (t.heard) { t.input.clear(); t.heard = false; t.firstOutputMs = -1; t.looked = false }
                t.input.append(e.text); t.lastInputAt = clock(); t.activity = t.lastInputAt
                taskNews?.userSpoke()
                send(VoiceEvent.Partial(t.input.toString().trim())); send(VoiceEvent.State(BotState.Listening))
            }
            is LiveEvent.OutputText -> { ensureHeard(); speakingNow(t); t.activity = clock(); t.entry?.let { log?.append(it, e.text) }; send(VoiceEvent.ReplyDelta(e.text)) }
            is LiveEvent.AudioOut -> {
                if (dropAudio) return
                ensureHeard(); speakingNow(t); t.activity = clock()
                if (!t.speaking) {
                    t.speaking = true
                    val since = if (t.lastInputAt >= 0) clock() - t.lastInputAt else 0L
                    send(VoiceEvent.Timing(TurnTiming(since, since, t.looked)))
                    audit?.record("voice_turn", """{"backend":"gemini_live","first_audio_ms":$since,"vision":${t.looked}}""", "ok")
                    send(VoiceEvent.State(BotState.Speaking))
                }
                speaker.play(e.pcm)
            }
            is LiveEvent.ToolCall -> { ensureHeard(); send(VoiceEvent.State(BotState.Working)); e.calls.forEach { runCall(it, t, finished) } }
            is LiveEvent.ToolCancel -> e.ids.forEach { t.pendingCalls.remove(it)?.cancel() }
            LiveEvent.Interrupted -> { dropAudio = false; t.entry?.let { log?.append(it, " [interrupted]"); log?.finish(it, ApiStatus.Ok) }; t.entry = null; speaker.flush(); t.speaking = false; t.heard = false; t.input.clear(); answered(t); send(VoiceEvent.State(BotState.Listening)) }
            LiveEvent.TurnComplete -> {
                dropAudio = false; t.speaking = false; t.input.clear(); t.activity = clock()
                t.entry?.let { log?.finish(it, ApiStatus.Ok) }; t.entry = null
                answered(t)
                if (t.ending) { t.endReason = "goodbye"; finished.complete(Unit) } else send(VoiceEvent.State(BotState.Listening))
            }
            is LiveEvent.Resumable -> t.handle = e.handle
            is LiveEvent.GoAway -> { /* the close that follows triggers the reconnect */ }
            is LiveEvent.Closed -> {
                t.connected = false; t.telling.clear()
                if (clock() - t.openedAt > STABLE_MS) t.reconnects = 0 // a long healthy stretch earns a fresh budget of retries
                when {
                    t.ending || finished.isCompleted -> { if (t.ending) t.endReason = "goodbye"; finished.complete(Unit) }
                    e.error && !LiveFailure.classify(e.reason).kind.retryable -> throw java.io.IOException(e.reason)
                    t.reconnects < maxReconnects -> {
                        // Resume with the handle when the server gave one; otherwise start a fresh session (the conversation so far is lost, but listening continues).
                        t.reconnects++
                        note(if (t.handle != null) "Connection dropped, reconnecting…" else "Connection dropped, starting a new session…")
                        delay(300L * t.reconnects)
                        session.open(config(t.handle)); t.openedAt = clock(); t.connected = true; t.speaking = false; t.heard = false
                        t.appState.forEach { (sec, text) -> session.sendContext(stateNote(sec, text)) }
                        taskNews?.pending()?.forEach { tell(it, t) }
                    }
                    e.error -> throw java.io.IOException(e.reason)
                    else -> { t.endReason = "server closed: ${e.reason}"; finished.complete(Unit) }
                }
            }
        }
    }

    private suspend fun ProducerScope<VoiceEvent>.runCall(call: LiveCall, t: Turn, finished: CompletableDeferred<Unit>) {
        val job = launch {
            val result = when (call.name) {
                END_TOOL -> { t.ending = true; ok(call) }
                LOOK_TOOL -> look(call, t)
                else -> tools.execute(call)
            }
            t.pendingCalls.remove(call.id)
            t.activity = clock()
            result.frame?.let { session.sendFrame(it); t.looked = true }   // e.g. the screen after `screenshot`: the model sees it with the result
            session.sendToolResponses(listOf(result))
            if (!t.speaking) send(VoiceEvent.State(BotState.Listening))
        }
        t.pendingCalls[call.id] = job
    }

    private suspend fun look(call: LiveCall, t: Turn): LiveResult {
        val capture = frame ?: return fail(call, "No camera")
        val facing = if ((call.args["facing"] as? JsonPrimitive)?.content == "back") CameraFacing.Back else CameraFacing.Front
        return try {
            session.sendFrame(capture(facing)); t.looked = true
            ok(call, "Frame sent from the ${facing.name.lowercase()} camera. Describe what you see.")
        } catch (c: CancellationException) { throw c } catch (e: Exception) { fail(call, e.message ?: "camera failed") }
    }

    private fun ok(call: LiveCall, message: String = "ok") = LiveResult(call.id, call.name, buildJsonObject { put("status", "completed"); put("message", message) })
    private fun fail(call: LiveCall, message: String) = LiveResult(call.id, call.name, buildJsonObject { put("status", "failed"); put("message", message) })

    companion object {
        /** The tools that exist only inside the live session (ending it, looking through the camera); also exported for the evals. */
        fun localDecls(hasCamera: Boolean): List<LiveToolDecl> = buildList {
            add(LiveToolDecl(END_TOOL, "Call when the user says goodbye or the conversation is clearly over. Say a short goodbye first."))
            if (hasCamera) add(LiveToolDecl(LOOK_TOOL, "Look through the phone camera so you can see what the user shows you. Call it before answering questions about what is in front of you.",
                """{"type":"object","properties":{"facing":{"type":"string","enum":["front","back"],"description":"front faces the user, back faces the room"}}}"""))
        }
        const val END_TOOL = "end_conversation"
        const val LOOK_TOOL = "look"
        /** Speech through the phone mic is quiet (RMS ~0.02..0.15), so scale it up to fill the wave. */
        const val MIC_GAIN = 7f
        const val MAX_MIC_RETRIES = 5
        /** A connection that stayed up this long counts as healthy, so earlier reconnects are forgiven. */
        const val STABLE_MS = 60_000L
    }
}
