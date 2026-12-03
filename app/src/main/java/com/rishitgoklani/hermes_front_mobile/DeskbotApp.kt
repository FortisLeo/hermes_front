package com.rishitgoklani.hermes_front_mobile

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import com.rishitgoklani.hermes_front_mobile.data.SettingsStore
import com.rishitgoklani.hermes_front_mobile.data.bridge.BridgeProtocol
import com.rishitgoklani.hermes_front_mobile.data.bridge.BridgeServer
import com.rishitgoklani.hermes_front_mobile.data.hermes.HermesClient
import com.rishitgoklani.hermes_front_mobile.data.persona.FilePersonaRepository
import com.rishitgoklani.hermes_front_mobile.data.persona.FileQuickActionsRepository
import com.rishitgoklani.hermes_front_mobile.data.shell.FileAuditLog
import com.rishitgoklani.hermes_front_mobile.data.wake.ModelDownloader
import com.rishitgoklani.hermes_front_mobile.data.wake.ModelStore
import com.rishitgoklani.hermes_front_mobile.data.wake.VoskKeywordSpotter
import com.rishitgoklani.hermes_front_mobile.data.camera.CameraXCameraPort
import com.rishitgoklani.hermes_front_mobile.data.capabilities.AmbientController
import com.rishitgoklani.hermes_front_mobile.data.capabilities.AndroidFaceCounter
import com.rishitgoklani.hermes_front_mobile.data.events.DeviceEventSource
import com.rishitgoklani.hermes_front_mobile.data.events.FileRoutineRepository
import com.rishitgoklani.hermes_front_mobile.data.events.MotionSource
import com.rishitgoklani.hermes_front_mobile.data.ui.AccessibilityUiAutomation
import com.rishitgoklani.hermes_front_mobile.data.ui.DeskbotAccessibilityService
import com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.SelfCheck
import com.rishitgoklani.hermes_front_mobile.domain.routines.DeviceEvent
import com.rishitgoklani.hermes_front_mobile.domain.routines.RoutineEngine
import com.rishitgoklani.hermes_front_mobile.domain.safety.KillSwitch
import com.rishitgoklani.hermes_front_mobile.domain.sense.MotionKind
import com.rishitgoklani.hermes_front_mobile.domain.voice.ConversationLoop
import com.rishitgoklani.hermes_front_mobile.domain.voice.VoiceLoopConfig
import com.rishitgoklani.hermes_front_mobile.domain.voice.WakeController
import com.rishitgoklani.hermes_front_mobile.data.speech.AndroidSpeechSynthesizer
import com.rishitgoklani.hermes_front_mobile.data.speech.AndroidSpeechToText
import com.rishitgoklani.hermes_front_mobile.data.ui.ServiceEnabler
import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.HermesGateway
import com.rishitgoklani.hermes_front_mobile.domain.RunVoiceTurn
import com.rishitgoklani.hermes_front_mobile.domain.SettingsRepository
import com.rishitgoklani.hermes_front_mobile.domain.SpeechSynthesizer
import com.rishitgoklani.hermes_front_mobile.domain.behavior.DebugSnapshot
import com.rishitgoklani.hermes_front_mobile.domain.behavior.DebugSource
import com.rishitgoklani.hermes_front_mobile.domain.behavior.RunCapability
import com.rishitgoklani.hermes_front_mobile.domain.face.FaceController
import com.rishitgoklani.hermes_front_mobile.domain.persona.Persona
import com.rishitgoklani.hermes_front_mobile.domain.persona.PersonaTheme
import com.rishitgoklani.hermes_front_mobile.ui.chat.ChatViewModel
import com.rishitgoklani.hermes_front_mobile.ui.settings.DebugViewModel
import com.rishitgoklani.hermes_front_mobile.ui.settings.SettingsViewModel
import com.rishitgoklani.hermes_front_mobile.ui.voice.VoiceViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** The only place implementations are bound to ports. Capability wiring lives in [CapabilityCatalog]. */
class AppContainer(private val app: Application, val crashLog: com.rishitgoklani.hermes_front_mobile.domain.diagnostics.CrashLog) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settings: SettingsRepository = SettingsStore(app)
    /** The system's trim requests fan out to everything that can rebuild what it holds (see TrimPolicy for when each lets go). */
    val trimmer = com.rishitgoklani.hermes_front_mobile.domain.memory.MemoryTrimmer { name, e -> android.util.Log.w("DeskbotMemory", "trim of $name failed: ${e.message}") }

    /** Root is probed once (in the background at start) and cached; Phone setup can re-check it. */
    val rootAccess: com.rishitgoklani.hermes_front_mobile.domain.root.RootAccess = com.rishitgoklani.hermes_front_mobile.domain.root.CachedRootAccess(
        com.rishitgoklani.hermes_front_mobile.domain.root.ShellRootProbe(com.rishitgoklani.hermes_front_mobile.data.shell.ProcessCommandRunner(timeoutSeconds = 15)))
    init { scope.launch { rootAccess.isRooted() } }

    @Volatile private var current = HermesConfig()
    @Volatile private var bridgeToken = ""
    init {
        settings.config.onEach { current = it }.launchIn(scope)
        settings.bridgeToken.onEach { bridgeToken = it }.launchIn(scope)
        ServiceEnabler.enableAccessibility(app); ServiceEnabler.enableNotificationListener(app)
    }

    // Every API exchange (Hermes chat, Gemini Live, bridge calls) for the Debug screen; memory only, secrets masked.
    @Volatile private var liveKey = ""
    val apiLog: com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiLog = com.rishitgoklani.hermes_front_mobile.domain.diagnostics.InMemoryApiLog(secrets = { listOf(current.apiKey, liveKey, bridgeToken) })
    /** The character of the avatar on screen, for the Hermes path's system context ("" for the eyes). */
    @Volatile private var hermesPersona = ""
    private val hermesClient = HermesClient({ current }, { "Current local date and time on the user's phone: " + com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.LocalTime.describe(java.time.ZonedDateTime.now()) + hermesPersona.let { if (it.isEmpty()) "" else "\n$it" } }, log = apiLog)
    val hermes: HermesGateway = hermesClient
    /** Long jobs the live conversation hands to Hermes (`hermes_task`); progress comes from the calls Hermes makes through the bridge. */
    val hermesTasks = com.rishitgoklani.hermes_front_mobile.domain.hermes.DelegateToHermes(hermesClient, scope, journal = com.rishitgoklani.hermes_front_mobile.data.hermes.FileTaskJournal(File(app.filesDir, "hermes_tasks.json")), unavailable = { if (com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesPlace.of(current) == com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesPlace.NotSetUp) "Hermes is not set up. Add it under Connect Hermes in the app." else null })
    private val tts = AndroidSpeechSynthesizer(app)
    val speaker: SpeechSynthesizer get() = tts
    // Gemini Live backend (optional): one streaming session instead of STT -> Hermes -> TTS. Settings (incl. the API key) live in DataStore only.
    val liveSettings = com.rishitgoklani.hermes_front_mobile.data.live.LiveSettingsStore(app)
    init { liveSettings.settings.onEach { liveKey = it.apiKey }.launchIn(scope); trimmer.register("apiLog", apiLog as com.rishitgoklani.hermes_front_mobile.domain.memory.Trimmable) }
    private val liveOut = com.rishitgoklani.hermes_front_mobile.data.live.AudioTrackLiveOutput(scope)
    /** The mouth follows whichever voice is sounding: Android TTS word progress or the Live voice's loudness. */
    val mouth: com.rishitgoklani.hermes_front_mobile.domain.face.MouthSource = object : com.rishitgoklani.hermes_front_mobile.domain.face.MouthSource {
        override val openness: StateFlow<Float> = kotlinx.coroutines.flow.combine(tts.openness, liveOut.level) { a, b -> maxOf(a, b) }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, 0f)
    }
    /** Set by MainActivity while it exists; asks it to enter picture-in-picture. */
    @Volatile var pipRequest: (() -> Boolean)? = null
    val avatar = com.rishitgoklani.hermes_front_mobile.domain.avatar.AvatarController()
    val avatarDir: File get() = File(app.filesDir, "avatar")
    val avatarLibraryDir: File get() = File(app.filesDir, "avatars")
    val avatarCatalog = com.rishitgoklani.hermes_front_mobile.data.avatar.OsaHttpCatalog(cacheDir = File(app.cacheDir, "avatar-thumbs"))
    // Avatar library: Room rows + optimized model files, the active slot in DataStore, and the use cases on top.
    private val avatarDb = com.rishitgoklani.hermes_front_mobile.data.avatar.DeskbotDatabases.create(app)
    val avatarLibrary: com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarLibrary = com.rishitgoklani.hermes_front_mobile.data.avatar.RoomAvatarLibrary(avatarDb.avatars())
    val avatarFiles: com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarFiles = com.rishitgoklani.hermes_front_mobile.data.avatar.FileAvatarFiles(avatarLibraryDir)
    val avatarSlot: com.rishitgoklani.hermes_front_mobile.domain.avatar.library.ActiveSlotStore = com.rishitgoklani.hermes_front_mobile.data.avatar.DataStoreActiveSlotStore.create(app)
    // Per-avatar voices: classified once from the model's names and body, remembered, overridable on the Avatars screen.
    private val avatarVoiceStore = com.rishitgoklani.hermes_front_mobile.data.avatar.FileAvatarVoiceStore(File(app.filesDir, "avatar_voices.json"))
    val avatarVoices = com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.AvatarVoiceResolver(avatarVoiceStore, com.rishitgoklani.hermes_front_mobile.data.avatar.LibraryTraitSource(avatarLibrary, avatarFiles), { liveSettings.settings.first().voice })
    /** The face on screen's voice, or null when the face is the eyes or "Match voice to avatar" is off. */
    private suspend fun currentVoice(): com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile? = if (liveSettings.settings.first().matchAvatarVoice) avatarVoices.profile(avatarSlot.current()) else null
    private val voiceFlow: kotlinx.coroutines.flow.Flow<com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile?> = kotlinx.coroutines.flow.merge(avatarSlot.slot().map { }, avatarVoiceStore.changes, liveSettings.settings.map { it.matchAvatarVoice }.distinctUntilChanged().map { }).map { currentVoice() }.distinctUntilChanged()
    private val importAvatar = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.ImportAvatar(avatarLibrary, avatarFiles, com.rishitgoklani.hermes_front_mobile.domain.avatar.library.GlbOptimizer(com.rishitgoklani.hermes_front_mobile.data.avatar.BitmapImageTranscoder()), { java.util.UUID.randomUUID().toString() }, System::currentTimeMillis)
    val selectAvatar = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.SelectAvatar(avatarLibrary, avatarSlot, System::currentTimeMillis)
    val cycleAvatar = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.CycleAvatar(avatarLibrary, avatarSlot, selectAvatar)
    val removeAvatar = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.RemoveAvatar(avatarLibrary, avatarFiles, avatarSlot)
    private val markProven = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.MarkProven(avatarLibrary)
    /** The one way a model becomes an avatar: optimize, store, add to the library, show it. */
    val avatarInstaller: com.rishitgoklani.hermes_front_mobile.domain.avatar.ModelInstaller = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.LibraryInstaller(importAvatar, selectAvatar)
    val avatarSnapshots = com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarSnapshots()
    /** Opens when the startup reconciliation (below) is done; the carousel and the startup preload wait for it instead of the main thread blocking. */
    private val prepareAvatar = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.PrepareAvatarStartup(
        com.rishitgoklani.hermes_front_mobile.domain.avatar.library.ReconcilePending(avatarLibrary, avatarSlot), avatarSlot, onError = { android.util.Log.w("DeskbotAvatar", "startup reconcile failed: ${it.message}") })
    val nativeGlSwitch: com.rishitgoklani.hermes_front_mobile.domain.avatar.library.NativeGlSwitch = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.GatedNativeGlSwitch(
        com.rishitgoklani.hermes_front_mobile.data.avatar.DataStoreNativeGlSwitch.create(app), prepareAvatar.gate)
    val avatarPosters = com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarPosters(File(app.cacheDir, "avatar_posters"))
    /** Poster and model of the saved avatar, prepared as soon as the activity starts (see MainActivity.onCreate). */
    val avatarStartup by lazy { com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarStartup(app, avatarPosters, avatarLibraryDir).also { trimmer.register("avatarStartup", it) } }
    val startupAvatar = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.StartupAvatar(avatarLibrary, avatarSlot, avatarFiles, nativeGlSwitch, ready = prepareAvatar.gate::await)
    /** A model proves itself once the viewer showed it and the app survived 20 s; until then a crash marks it BROKEN at the next start. */
    private fun proveLater(id: String) { scope.launch { kotlinx.coroutines.delay(20_000); markProven(id) } }
    val audit = FileAuditLog(File(app.filesDir, "audit.log"))

    // Face, personas, quick actions
    val face = FaceController(scope)
    val personas = FilePersonaRepository(File(app.filesDir, "personas"))
    val quickActions = FileQuickActionsRepository(File(app.filesDir, "quick_actions.json"))
    private val _theme = MutableStateFlow(PersonaTheme())
    val theme: StateFlow<PersonaTheme> = _theme

    @Volatile private var activePersona: Persona? = null
    /** Android TTS (Hermes path): the persona's rate and pitch times the face's voice. */
    private suspend fun applyTtsVoice(p: Persona) { val prof = currentVoice(); tts.setVoice(com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.TtsVoice.rate(p.voiceRate, prof), com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.TtsVoice.pitch(p.voicePitch, prof)) }
    suspend fun applyPersona(p: Persona) {
        activePersona = p
        face.resetTweaks(); face.tweak { p.tweaks() }; face.setMood(p.mood())
        applyTtsVoice(p); _theme.value = p.theme
    }

    // Safety: kill switch halts voice, speech and refuses bridge calls until reset locally.
    val kill: KillSwitch = KillSwitch(onTrigger = {
        hermesTasks.cancelAll(); demonstration.discard(); scope.launch { meetings.stop(summarise = false) }; wake.stop(); tts.stop(); face.setMood(com.rishitgoklani.hermes_front_mobile.domain.face.Mood.Scared)
        audit.record("kill_switch", "triggered", "active")
    })
    /** The hardware emergency stop (volume down three times) works as soon as the accessibility service is on, also in safe mode. */
    init { DeskbotAccessibilityService.onKillCombo = { kill.trigger("volume-down x3") } }
    fun resetKill() { kill.reset(); scope.launch { applyPersona(personas.active()) } }

    // Always-listening voice (wake word + barge-in) with camera attached to "what is this" style requests
    private val prefs = app.getSharedPreferences("deskbot", android.content.Context.MODE_PRIVATE)
    val modelStore = ModelStore(File(app.filesDir, "vosk"), ModelDownloader.SMALL_EN_SHA256, { to -> ModelDownloader.download(ModelDownloader.SMALL_EN_URL, to) })
    private val camera = CameraXCameraPort(app)
    val runVoiceTurn = RunVoiceTurn(AndroidSpeechToText(app), hermes, tts, camera, { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }, audit = audit)
    /** One spotter (one Vosk model in memory) for both voice loops. */
    private val spotter = VoskKeywordSpotter(modelStore, scope).also { trimmer.register("wakeModel", it) }
    /** From Settings; the older hand-set preference still counts while the field is empty. */
    @Volatile private var wakePhrases = com.rishitgoklani.hermes_front_mobile.domain.voice.WakePhrases.parse(prefs.getString("wake_phrases", null))
    private val voiceConfig = VoiceLoopConfig(wakeSource = { wakePhrases })
    private val loop = ConversationLoop(spotter, runVoiceTurn, tts, voiceConfig,
        onWake = { face.react(com.rishitgoklani.hermes_front_mobile.domain.face.Reaction.Glance) }, onKill = { kill.trigger("voice: $it") })
    private val skillSource = com.rishitgoklani.hermes_front_mobile.data.live.AssetSkillSource(app.assets)
    private val liveRun: com.rishitgoklani.hermes_front_mobile.domain.live.RunLiveSession by lazy {
        val guard = { if (kill.isActive()) "Kill switch active: reset it on the phone" else null }
        val tools = com.rishitgoklani.hermes_front_mobile.domain.live.LiveToolBridge(capabilities, runCapability, com.rishitgoklani.hermes_front_mobile.domain.live.LivePrompt.HOT_TOOLS,
            local = listOf(com.rishitgoklani.hermes_front_mobile.domain.live.LiveSkillTool.create(skillSource), com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTaskTool.create(hermesTasks)), denied = guard, unavailable = { advertised.unavailable(it) })
        com.rishitgoklani.hermes_front_mobile.domain.live.RunLiveSession(
            session = com.rishitgoklani.hermes_front_mobile.data.live.GeminiLiveClient(apiKey = { liveSettings.settings.first().apiKey }, log = apiLog),
            mic = com.rishitgoklani.hermes_front_mobile.data.live.AudioRecordLiveInput(), speaker = liveOut, tools = tools,
            settings = { liveSettings.settings.first() },
            prompt = { all -> val p = activePersona; com.rishitgoklani.hermes_front_mobile.domain.live.LivePrompt.build(com.rishitgoklani.hermes_front_mobile.domain.live.LivePrompt.DEFAULT_NAME, p?.tone.orEmpty(), p?.description.orEmpty(), if (all) skillSource.list() else emptyList(),
                rooted = rootAccess.status.value == com.rishitgoklani.hermes_front_mobile.domain.root.RootStatus.Rooted, hermes = com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesPlace.of(current)) },
            frame = { facing -> camera.capture(facing, 140_000) }, audit = audit, log = apiLog,
            appState = appState.updates(), voice = { currentVoice() }, voiceChanges = voiceFlow.drop(1),
            taskNews = hermesTasks, delegatedWork = { hermesTasks.busy })
    }
    /** What the bottom-right wave shows: whether a live conversation runs and how loud the user is (the microphone only). */
    val liveActivity: com.rishitgoklani.hermes_front_mobile.domain.live.LiveActivity get() = liveRun
    /** True when Gemini Live is switched on and has a key: the wave becomes a tap-to-talk button. */
    val liveReady: StateFlow<Boolean> = liveSettings.settings.map { it.ready }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, false)
    private var liveStartedByTap = false
    private val hermesFallback = com.rishitgoklani.hermes_front_mobile.domain.voice.HermesFallback(
        available = { com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesPlace.of(current) != com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesPlace.NotSetUp },
        announce = { tts.enqueue(it); tts.awaitDone() }, turn = { loop.turnOnce() })
    private val liveLoop = com.rishitgoklani.hermes_front_mobile.domain.voice.LiveConversationLoop(spotter, { liveRun }, voiceConfig,
        onWake = { face.react(com.rishitgoklani.hermes_front_mobile.domain.face.Reaction.Glance) }, onKill = { kill.trigger("voice: $it") },
        onError = { android.util.Log.w("DeskbotLive", "session failed: ${it.message}") }, fallback = hermesFallback)
    val wake: WakeController = WakeController(
        com.rishitgoklani.hermes_front_mobile.domain.voice.SwitchingVoiceLoop(loop, liveLoop, { liveSettings.settings.first().ready }), scope, { prefs.edit().putBoolean("wake", it).apply() })
    init {
        // A new wake phrase applies at once; new Gemini settings are worth trying straight away.
        val legacy = wakePhrases
        scope.launch { liveSettings.settings.map { it.wakePhrases }.distinctUntilChanged().collect { raw ->
            val next = if (raw.isBlank()) legacy else com.rishitgoklani.hermes_front_mobile.domain.voice.WakePhrases.parse(raw)
            if (next != wakePhrases) { wakePhrases = next; if (wake.enabled.value) { wake.stop(save = false); wake.start(save = false) } }
        } }
        scope.launch { liveSettings.settings.map { Triple(it.enabled, it.apiKey, it.model) }.distinctUntilChanged().collect { hermesFallback.reset() } }
    }
    // Audio focus while the bot talks (music ducks; a call or another app taking focus cuts the speech) and a pause of listening during phone calls.
    private val speechFocus = com.rishitgoklani.hermes_front_mobile.domain.voice.SpeechFocus(com.rishitgoklani.hermes_front_mobile.data.audio.AndroidAudioFocus(app)) { interruptSpeech() }
    private val callState = com.rishitgoklani.hermes_front_mobile.data.audio.AndroidCallState(app, scope)
    init {
        speechFocus.bind(scope, kotlinx.coroutines.flow.combine(liveOut.playing, tts.speaking) { a, b -> a || b })
        scope.launch { com.rishitgoklani.hermes_front_mobile.domain.voice.PauseVoiceDuringCalls(callState.inCall, wake, canResume = { !kill.isActive() && !safeMode.value }).run() }
    }
    // Subtitles: both backends publish Partial / Heard / ReplyDelta on the wake loop's events.
    private val _captions = MutableStateFlow(com.rishitgoklani.hermes_front_mobile.domain.voice.CaptionState())
    val captions: StateFlow<com.rishitgoklani.hermes_front_mobile.domain.voice.CaptionState> = _captions
    val captionsEnabled: StateFlow<Boolean> = liveSettings.settings.map { it.captions }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, true)
    init { scope.launch { wake.events.collect { e -> _captions.value = com.rishitgoklani.hermes_front_mobile.domain.voice.Captions.reduce(_captions.value, e) } } }
    // The backend is chosen when the loop starts, so switching it in Settings restarts a running loop.
    init { scope.launch { liveSettings.settings.map { it.ready }.distinctUntilChanged().drop(1).collect { if (wake.enabled.value) { wake.stop(); wake.start() } } } }
    init { scope.launch { wake.events.collect { e -> if (e is com.rishitgoklani.hermes_front_mobile.domain.VoiceEvent.Expression) face.apply(e.expr) } } }
    fun showWhenLocked(): Boolean = prefs.getBoolean("show_locked", false)
    fun wakeWanted(): Boolean = prefs.getBoolean("wake", false) && !kill.isActive() && !safeMode.value
    fun resumeWakeIfEnabled() { if (!meetings.recording && prefs.getBoolean("wake", false) && !kill.isActive() && !safeMode.value) wake.start(save = false) }

    // Meeting notes: the offline speech model transcribes while the voice loop is paused; only a tool-less model sees the transcript.
    val meetingStore: com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingStore = com.rishitgoklani.hermes_front_mobile.data.meeting.FileMeetingStore(File(app.filesDir, "meetings"))
    val meetings: com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingRecorder = com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingRecorder(spotter, meetingStore,
        com.rishitgoklani.hermes_front_mobile.data.live.GeminiTextModel({ liveSettings.settings.first().apiKey }),
        object : com.rishitgoklani.hermes_front_mobile.domain.meeting.MicOwner {
            private var resume = false
            override suspend fun acquire() { resume = wake.enabled.value; if (resume) wake.stop(save = false); kotlinx.coroutines.delay(600) }
            override fun release() { if (resume && !kill.isActive() && !safeMode.value) wake.start(save = false); resume = false }
        }, scope, announce = { text -> tts.enqueue(text); notificationPoster.post("Meeting notes", text) })

    // Event routines, motion, ambient light
    val routines = FileRoutineRepository(File(app.filesDir, "routines.json"))
    private val ambient = AmbientController(app, scope)
    val motionLog = com.rishitgoklani.hermes_front_mobile.domain.sense.MotionLog()
    private val motionEnabled: StateFlow<Boolean> = liveSettings.settings.map { it.motionReactions }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, true)
    private val reactToMotion by lazy { com.rishitgoklani.hermes_front_mobile.domain.sense.ReactToMotion(face, scope, enabled = { motionEnabled.value },
        maySpeak = { !kill.isActive() && !safeMode.value && !callState.inCall.value && meetings.status.value == null && !liveRun.active.value && wake.state.value == com.rishitgoklani.hermes_front_mobile.domain.BotState.Idle && !tts.speaking.value },
        speak = { tts.enqueue(it) }) }
    private val motion = MotionSource(app, motionLog) { k ->
        scope.launch { reactToMotion(k); engine.onEvent(DeviceEvent.Motion(k.name.lowercase())) }
    }
    /** How the phone leans and is pushed, for the 3D avatar; still while movement reactions are off. */
    val sway: kotlinx.coroutines.flow.Flow<com.rishitgoklani.hermes_front_mobile.domain.sense.Sway> by lazy {
        kotlinx.coroutines.flow.combine(motion.sway, motionEnabled) { s, on -> if (on) s else com.rishitgoklani.hermes_front_mobile.domain.sense.Sway.Still }
    }
    private val uiForChecks = AccessibilityUiAutomation(app)
    private val selfChecks = listOf(
        SelfCheck("bridge") { if (bridgeToken.isEmpty()) "token not set" else null },
        SelfCheck("speech engine") { if (tts.isReady()) null else "TTS not ready" },
        SelfCheck("accessibility") { runCatching { uiForChecks.screenSize() }.fold({ null }, { it.message }) },
        SelfCheck("notification access") { if (com.rishitgoklani.hermes_front_mobile.data.notifications.DeskbotNotificationListener.instance != null) null else "listener not connected" },
        SelfCheck("camera") { runCatching { camera.capture(com.rishitgoklani.hermes_front_mobile.domain.CameraFacing.Front, 140_000).size }.fold({ if (it > 1000) null else "empty frame" }, { it.message }) },
        SelfCheck("hermes") { if (debugSource.snapshot().hermesHealthy) null else "API server unreachable" },
        SelfCheck("kill switch") { if (kill.isActive()) "ACTIVE: ${kill.reason}" else null },
    )

    // Safe mode after repeated crashes; places for geofence routines
    private val launchStore = com.rishitgoklani.hermes_front_mobile.data.events.FileLaunchStore(File(app.filesDir, "launches.txt"))
    private val crashGuard = com.rishitgoklani.hermes_front_mobile.domain.safety.CrashLoopGuard(launchStore)
    val safeMode = MutableStateFlow(crashGuard.onLaunch())
    init { scope.launch { kotlinx.coroutines.delay(60_000); crashGuard.markHealthy() } }
    fun exitSafeMode() { crashGuard.markHealthy(); safeMode.value = false; startSensing(); resumeWakeIfEnabled() }
    val places = com.rishitgoklani.hermes_front_mobile.data.events.FilePlaceRepository(File(app.filesDir, "places.json"))

    private val macroStore = com.rishitgoklani.hermes_front_mobile.data.events.FileMacroStore(File(app.filesDir, "macros.json"))
    val macros = com.rishitgoklani.hermes_front_mobile.domain.macro.MacroRecorder(onChange = macroStore::save).also { it.load(macroStore.load()) }
    // Teach by showing: the user's own taps become a macro. Surroundings are read when a lesson starts (the keyboard can change).
    private var demoSurroundings: com.rishitgoklani.hermes_front_mobile.domain.macro.DemoSurroundings? = null
    val demonstration = com.rishitgoklani.hermes_front_mobile.domain.macro.Demonstration(macros) { demoSurroundings ?: com.rishitgoklani.hermes_front_mobile.data.ui.androidDemoSurroundings(app).also { demoSurroundings = it } }
    init {
        scope.launch {
            demonstration.lesson.map { it != null }.distinctUntilChanged().collect { on ->
                demoSurroundings = null
                DeskbotAccessibilityService.onUserAction = if (on) demonstration::on else null
                if (on) notificationPoster.post("Deskbot is watching your steps", "Open Deskbot and tap Save when you are done.")
            }
        }
    }
    /** Teaching starts from the home screen: the next app the user opens is the first step. */
    private suspend fun goHomeToTeach() { kotlinx.coroutines.delay(1_500); runCatching { com.rishitgoklani.hermes_front_mobile.data.ui.AccessibilityUiAutomation(app).global(com.rishitgoklani.hermes_front_mobile.domain.ui.GlobalAction.Home) } }
    fun teach(name: String) { if (!kill.isActive() && demonstration.start(name)) scope.launch { goHomeToTeach() } }
    private val visualWatcher = com.rishitgoklani.hermes_front_mobile.data.capabilities.AndroidFrameThumbnailer().let { thumbs -> com.rishitgoklani.hermes_front_mobile.domain.sense.VisualWatcher(camera, thumbs, scope, diagnostics = { android.util.Log.d("DeskbotVisual", it) }) { score, _ -> audit.record("visual_change", score.toString(), "event"); engine.onEvent(DeviceEvent.VisualChange(score)) } }
    private val soundWatcher = com.rishitgoklani.hermes_front_mobile.data.capabilities.SoundWatcher(scope, { runCatching { com.rishitgoklani.hermes_front_mobile.data.capabilities.soundLevelCapability().executor.execute(kotlinx.serialization.json.JsonObject(emptyMap())).data?.get("peak_dbfs")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content.toDouble() } }.getOrNull() }) { label, db -> audit.record("sound_spike", "$label $db", "event"); engine.onEvent(DeviceEvent.Sound(label, db)) }

    // Generative UI
    val a2ui = com.rishitgoklani.hermes_front_mobile.domain.a2ui.A2uiStore()
    private val _screenRequests = kotlinx.coroutines.flow.MutableSharedFlow<com.rishitgoklani.hermes_front_mobile.domain.a2ui.Surface>(extraBufferCapacity = 8)
    val screenRequests: kotlinx.coroutines.flow.SharedFlow<com.rishitgoklani.hermes_front_mobile.domain.a2ui.Surface> = _screenRequests

    // Self-contained features (ranking, now playing, charge cap, health checks, reminders, routine templates) share one notification source/poster.
    private val notificationHistory = com.rishitgoklani.hermes_front_mobile.domain.notifications.NotificationHistory()
    private val notificationSource = com.rishitgoklani.hermes_front_mobile.data.notifications.ListenerNotificationSource(app, notificationHistory)
    private val notificationPoster = com.rishitgoklani.hermes_front_mobile.data.notifications.AndroidNotificationPoster(app, R.mipmap.ic_launcher)
    private val extras = ExtraFeatures(app, scope, tts, kill, { runCapability }, notificationSource, com.rishitgoklani.hermes_front_mobile.data.notifications.AndroidNotificationPoster(app, R.mipmap.ic_launcher, 5000), File(app.filesDir, "audit.log"))

    /** Where the user is in the app (the UI reports it). */
    val uiContext = com.rishitgoklani.hermes_front_mobile.domain.appstate.UiContext()
    /** Every slice of app state behind one door: the `app_state` tool reads it, the live session is pushed its changes. Add a provider here to teach the bot about something new. */
    val appState = com.rishitgoklani.hermes_front_mobile.domain.appstate.AppStateRegistry(listOf(
        com.rishitgoklani.hermes_front_mobile.domain.appstate.FaceStateProvider(avatarSlot, avatarLibrary, face),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.VoiceStateProvider(wake.state, wake.enabled, { liveRun }, liveReady),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.SafetyStateProvider(kill, safeMode),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.MotionStateProvider(motionLog, { motionEnabled.value }),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.ScreenStateProvider(uiContext, a2ui),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.PersonaStateProvider({ activePersona?.name }, { activePersona?.tone }),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.LiveSettingsStateProvider(liveSettings),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.VoiceStyleStateProvider { currentVoice() },
        com.rishitgoklani.hermes_front_mobile.domain.hermes.TasksStateProvider(hermesTasks),
        com.rishitgoklani.hermes_front_mobile.domain.appstate.PhoneStateProvider(rootAccess, { current }, { relayStatus.value.describe() }),
    ))
    /** Eval mode (debug builds only; the receiver that switches it on is declared in the debug manifest). Records and fakes tool calls while an eval run is on. */
    val evalMode = com.rishitgoklani.hermes_front_mobile.domain.eval.EvalMode(store = if (BuildConfig.DEBUG) com.rishitgoklani.hermes_front_mobile.data.eval.FileEvalStore(File(app.filesDir, "eval/active")) else null)
    // An eval run survives an app restart: coming back with eval mode off would let the rest of the run act for real.
    init { evalMode.restore() }
    private val paymentTools get() = com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard.TOOLS
    /** Every capability: payment-like taps need the user's yes (confirm=true); in debug builds eval mode wraps on top and refuses them outright. */
    private fun wrapCapability(c: com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability): com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability {
        val screen: suspend () -> com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode? = { runCatching { uiForChecks.tree() }.getOrNull() }
        val paid = if (c.name in paymentTools) c.copy(executor = com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentConfirmExecutor(c.name, c.executor, screen)) else c
        // The agent's main-screen taps may not land on the virtual screen's preview window (its Hand back button is the user's).
        val guarded = if (c.name in com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewAreaGuard.TOOLS) paid.copy(executor = com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewAreaGuard(c.name, paid.executor, virtualScreen.previewArea)) else paid
        // vscreen_act has its own payment stop inside; eval mode checks it too, against the virtual screen rather than the user's.
        val checked: suspend () -> com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode? = if (c.name == "vscreen_act") ({ virtualScreen.tree() }) else screen
        val wrapped = if (BuildConfig.DEBUG) evalMode.wrap(guarded) { tool, a -> if (tool in paymentTools || tool == "vscreen_act") com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard.target(tool, a, checked) else null } else guarded
        // Outermost: a model cannot send a text in the same breath as the request, whatever it puts in confirm.
        return if (c.name == "sms_send") wrapped.copy(executor = com.rishitgoklani.hermes_front_mobile.domain.messaging.SmsConfirmGate(wrapped.executor)) else wrapped
    }
    /** The agent's own screen (needs root). */
    val virtualScreen = VirtualScreenWiring(app, scope, audit, kill, voice = { line -> if (!liveActivity.active.value) tts.enqueue(line) })
    val capabilities: com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry = CapabilityCatalog.build(CatalogDeps(
        rootAccess, { uiContext.visible.value || android.provider.Settings.canDrawOverlays(app) }, app, tts, scope, audit, File(app.filesDir, "audit.log"), face, personas, quickActions, ::applyPersona, wake, modelStore::isReady, camera,
        AndroidFaceCounter(), kill, routines, ambient, selfChecks, a2ui,
        { surface -> _screenRequests.tryEmit(surface); if (!(surface == com.rishitgoklani.hermes_front_mobile.domain.a2ui.Surface.Overlay && android.provider.Settings.canDrawOverlays(app))) runCatching { app.startActivity(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) } }, places, { safeMode.value }, visualWatcher, soundWatcher,
        Triple({ prefs.getBoolean("show_locked", false) }, { v: Boolean -> prefs.edit().putBoolean("show_locked", v).apply() }, { runCatching { app.startActivity(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) } }),
        macros, { runCapability }, { capabilitiesRef() }, onFaceSeen = { scope.launch { engine.onEvent(DeviceEvent.FaceSeen()) } }, avatar = avatar, pip = { pipRequest }, avatarCatalog = avatarCatalog, avatarInstaller = avatarInstaller,
        avatarLibraryTool = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.avatarLibraryCapability(avatarLibrary, avatarSlot, selectAvatar, cycleAvatar, removeAvatar),
        notificationHistory = notificationHistory, notificationSource = notificationSource, poster = notificationPoster, extra = extras.capabilities + virtualScreen.capabilities + com.rishitgoklani.hermes_front_mobile.domain.appstate.appStateCapability(appState) + com.rishitgoklani.hermes_front_mobile.domain.meeting.meetingCapability(meetings, meetingStore), video = camera, trimmer = trimmer, demonstration = demonstration, onTeach = { scope.launch { goHomeToTeach() } }, wrap = ::wrapCapability))
    private fun capabilitiesRef(): com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry = capabilities
    val runCapability: RunCapability = RunCapability(capabilities)
    /** The tools offered to Hermes and Gemini on this phone. */
    val advertised = com.rishitgoklani.hermes_front_mobile.domain.root.AdvertisedTools(capabilities, rootAccess)

    /** A tap on the face or the wave while the bot talks: cut the speech now (Live keeps the conversation open; the Hermes voice just stops talking). */
    fun interruptSpeech() { if (liveRun.active.value) liveRun.interrupt() else tts.stop() }

    /** The wave button: starts listening right away (no wake phrase) and keeps listening until tapped again; a second tap stops it. */
    fun toggleLiveListening() {
        if (liveRun.active.value) { liveLoop.requestStop(); return }
        if (kill.isActive() || meetings.recording) return
        liveStartedByTap = !wake.enabled.value          // when the always-listening loop was off, tapping must not leave it running afterwards
        if (!wake.enabled.value) wake.start(save = false)
        liveLoop.requestStart()
    }
    init { scope.launch { liveRun.active.drop(1).collect { on -> if (!on && liveStartedByTap) { liveStartedByTap = false; wake.stop() } } } }
    val engine = RoutineEngine(routines, runCapability, audit = audit)
    val handleUiAction = com.rishitgoklani.hermes_front_mobile.domain.a2ui.HandleUiAction(a2ui, runCapability, hermes, tts)
    val statusProvider = com.rishitgoklani.hermes_front_mobile.ui.a2ui.StatusProvider { kind ->
        val r = runCapability("battery"); val d = r.data
        when (kind) {
            "battery" -> (d?.get("percent") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toFloatOrNull()?.let { it to "${it.toInt()}%" }
            "temperature" -> (d?.get("temp_c") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toFloatOrNull()?.let { it to "${it.toInt()} °C" }
            else -> null
        }
    }

    /** #414: the A2UI overlay surface as a real window above other apps; [overlayController].fallback tells the in-app UI to draw it itself when the window cannot be used. */
    val overlayController = com.rishitgoklani.hermes_front_mobile.domain.overlay.A2uiOverlayController(a2ui, A2uiWindowOverlay(app, a2ui, statusProvider) { act -> scope.launch { handleUiAction(act) } }, scope).also { it.start() }

    private val placeTracker = com.rishitgoklani.hermes_front_mobile.domain.sense.PlaceTracker()
    private fun hourNow() = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)

    // Persona behaviors (#322 #325 #326 #332-#338): one registry, one hub; quiet context gates speech (#333).
    private val quietContext = com.rishitgoklani.hermes_front_mobile.data.presence.AndroidQuietContext(app, hour = ::hourNow)
    private val escalation = com.rishitgoklani.hermes_front_mobile.domain.presence.Escalation()
    private val taskSupervisor = com.rishitgoklani.hermes_front_mobile.domain.presence.TaskSupervisor(scope)
    private val behaviors = com.rishitgoklani.hermes_front_mobile.domain.presence.BehaviorRegistry(listOf(
        com.rishitgoklani.hermes_front_mobile.domain.presence.StatusDisplay(),
        com.rishitgoklani.hermes_front_mobile.domain.presence.ToneResponder(),
        com.rishitgoklani.hermes_front_mobile.domain.presence.GreetingBehavior(com.rishitgoklani.hermes_front_mobile.domain.face.ArrivalGreeter(hour = ::hourNow), hour = ::hourNow),
        com.rishitgoklani.hermes_front_mobile.domain.presence.AttentionCue(),
        com.rishitgoklani.hermes_front_mobile.domain.presence.ProactiveSuggestions(com.rishitgoklani.hermes_front_mobile.data.presence.AndroidUpcomingEvents(app), hour = ::hourNow),
        escalation, taskSupervisor,
        com.rishitgoklani.hermes_front_mobile.domain.presence.AmbientAwareness(com.rishitgoklani.hermes_front_mobile.data.presence.AndroidAmbientSense(app) {
            // The microphone belongs to the live conversation while one runs; sampling it for room noise at the same time could interrupt the stream.
            if (liveActivity.active.value) null else runCatching { com.rishitgoklani.hermes_front_mobile.data.capabilities.soundLevelCapability().executor.execute(kotlinx.serialization.json.JsonObject(emptyMap())).data?.get("peak_dbfs")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content.toDouble().toInt() } }.getOrNull()
        }),
        com.rishitgoklani.hermes_front_mobile.domain.presence.RoutineLearning(com.rishitgoklani.hermes_front_mobile.data.presence.FileAuditSource(File(app.filesDir, "audit.log")), hour = ::hourNow, utcOffsetMs = { java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong() }),
    ))
    private val hub = com.rishitgoklani.hermes_front_mobile.domain.presence.BehaviorHub(behaviors, quietContext, com.rishitgoklani.hermes_front_mobile.domain.presence.BodyCueSink(tts, face, runCapability))
    init {
        capabilities.register(com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.quietStatusCapability(quietContext, hub))
        capabilities.register(com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.alertCapability(escalation, hub))
        capabilities.register(com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.taskCapability(taskSupervisor, { capabilities }, { runCapability }))
        capabilities.register(com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.routineSuggestCapability(com.rishitgoklani.hermes_front_mobile.data.presence.FileAuditSource(File(app.filesDir, "audit.log")), utcOffsetMs = { java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong() }))
    }
    private val fusion = com.rishitgoklani.hermes_front_mobile.domain.sense.ArrivalFusion()
    init {
        // A model still PENDING means the app died before it proved itself: mark it BROKEN (the library shows it) and show the eyes.
        // Avatar safety: if the process died twice in a row while the 3D avatar was on (the phone is memory-starved), fall back to the eyes face.
        val d = com.rishitgoklani.hermes_front_mobile.domain.avatar.AvatarSafety.onStart(prefs.getBoolean("avatar_mode", false), prefs.getInt("avatar_unclean", 0))
        prefs.edit().putInt("avatar_unclean", d.uncleanCount).apply()
        scope.launch(Dispatchers.IO) { prepareAvatar(d.avatarOn) }   // reconcile + safety fallback off the main thread; the gate keeps avatars undrawn until it is done
        scope.launch { kotlinx.coroutines.delay(60_000); prefs.edit().putInt("avatar_unclean", 0).apply() }
        // The old single model.vrm becomes the first library entry (once), then the legacy files go.
        scope.launch(Dispatchers.IO) {
            prepareAvatar.gate.await()
            val legacy = File(avatarDir, "model.vrm")
            if (legacy.isFile) {
                val bytes = runCatching { legacy.readBytes() }.getOrNull()
                val entry = com.rishitgoklani.hermes_front_mobile.domain.avatar.library.MigrateLegacyAvatar(avatarLibrary, importAvatar, markProven, selectAvatar)(bytes, prefs.getBoolean("avatar_mode", false))
                if (entry != null || avatarLibrary.all().isNotEmpty()) { legacy.delete(); File(avatarDir, "model.prev.vrm").delete(); File(avatarDir, "snap.png").delete() }
            }
        }
        // The slot is the truth; AvatarController.enabled mirrors it (and the avatar_mode tool flips the slot back through the controller).
        scope.launch { avatarSlot.slot().collect { slot -> avatar.setEnabled(slot is com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot.Model); prefs.edit().putBoolean("avatar_mode", slot is com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot.Model).apply() } }
        scope.launch {
            avatar.state.map { it.enabled }.distinctUntilChanged().drop(1).collect { want ->
                val cur = avatarSlot.current(); val isModel = cur is com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot.Model
                if (want && !isModel) {
                    val last = avatarLibrary.all().filter { it.status != com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarStatus.BROKEN }.maxByOrNull { it.lastUsedAt }
                    if (last != null) selectAvatar(com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot.Model(last.id)) else avatar.setEnabled(false)
                } else if (!want && isModel) selectAvatar(com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot.Eyes)
            }
        }
        scope.launch { face.state.collect { avatar.setFace(it.mood, it.moodIntensity, it.reaction, it.reactionIntensity); avatar.look(it.lookX, it.lookY) } }
        scope.launch { mouth.openness.collect { avatar.setMouth(it) } }   // TTS words and the Live voice's loudness both move the mouth
    }

    // Floating avatar: while the app is minimised the 3D avatar sits bottom right over other apps (no background); see FloatingAvatarController.
    val avatarSurfaces = com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarSurfaces()
    private val floatingAvatar: FloatingAvatarController = FloatingAvatarController(
        scope, { com.rishitgoklani.hermes_front_mobile.ui.avatar.FloatingAvatarWindow(app, avatarStartup, avatarLibraryDir, avatarDir, avatarSurfaces, avatar.state, sway,
            { if (prefs.contains("float_x")) com.rishitgoklani.hermes_front_mobile.domain.avatar.floating.BubblePos(prefs.getInt("float_x", 0), prefs.getInt("float_y", 0)) else null },
            { p -> prefs.edit().putInt("float_x", p.x).putInt("float_y", p.y).apply() },
            { runCatching { app.startActivity(android.content.Intent(app, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) } },
            { floatingAvatar.dismiss() }) },
        uiContext, settings.floatingAvatar, { android.provider.Settings.canDrawOverlays(app) }, kill.active, safeMode, avatarSlot, avatarLibrary, { avatarFiles.modelPath(it) != null })
    fun overlayAllowed(): Boolean = android.provider.Settings.canDrawOverlays(app)
    private var sensing = false
    /**
     * Delegated Hermes tasks that end, or ask something, while no conversation is open are still announced: notification, face reaction and, in front,
     * a spoken line. Tasks the last run left open are reported as lost first. Called once from [DeskbotApp.onCreate], also in safe mode.
     */
    fun startTaskNews() {
        hermesTasks.recover()
        com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTaskAnnouncer(scope, hermesTasks, liveActivity.active, { uiContext.visible.value }, quietContext, notificationPoster, tts, face::react).start()
    }

    fun startSensing() {
        if (safeMode.value || sensing) return; sensing = true
        // Geofence polling: battery- and distance-aware interval, backs off when location fixes fail (see GeofencePoller).
        val poller = com.rishitgoklani.hermes_front_mobile.domain.sense.GeofencePoller(places, { locationOnce(app) }, com.rishitgoklani.hermes_front_mobile.data.capabilities.AndroidBatteryStatusReader(app), placeTracker, { !kill.isActive() }) { engine.onEvent(it) }
        scope.launch { kotlinx.coroutines.delay(30_000); while (true) kotlinx.coroutines.delay(poller.pollOnce()) }
        engine.observe { e -> extras.onEvent(e) }
        extras.start()
        engine.observe { e ->
            if (!kill.isActive()) hub.dispatch(com.rishitgoklani.hermes_front_mobile.domain.presence.Input.Device(e))
            if (e is DeviceEvent.WifiDisconnected) fusion.wifiLost()
            val sig = when (e) {
                is DeviceEvent.FaceSeen -> com.rishitgoklani.hermes_front_mobile.domain.sense.PresenceSignal.Face
                is DeviceEvent.Sound -> com.rishitgoklani.hermes_front_mobile.domain.sense.PresenceSignal.Sound
                is DeviceEvent.Motion -> com.rishitgoklani.hermes_front_mobile.domain.sense.PresenceSignal.Motion
                is DeviceEvent.VisualChange -> com.rishitgoklani.hermes_front_mobile.domain.sense.PresenceSignal.Visual
                is DeviceEvent.WifiConnected -> com.rishitgoklani.hermes_front_mobile.domain.sense.PresenceSignal.Wifi
                else -> null
            }
            sig?.let { s -> fusion.signal(s)?.let { p -> audit.record("presence", if (p.arrived) "arrived" else "departed", "event"); scope.launch { engine.onEvent(p) } } }
        }
        scope.launch { while (true) { kotlinx.coroutines.delay(60_000); fusion.tick()?.let { p -> audit.record("presence", "departed", "event"); engine.onEvent(p) } } }
        scope.launch { hub.runTicks(15_000) }
        scope.launch { wake.events.collect { v ->
            if (kill.isActive()) return@collect
            when (v) {
                is com.rishitgoklani.hermes_front_mobile.domain.VoiceEvent.State -> hub.dispatch(com.rishitgoklani.hermes_front_mobile.domain.presence.Input.State(v.state))
                is com.rishitgoklani.hermes_front_mobile.domain.VoiceEvent.Heard -> hub.dispatch(com.rishitgoklani.hermes_front_mobile.domain.presence.Input.Heard(v.text))
                else -> {}
            }
        } }
        motion.start()
        DeviceEventSource(app, scope) { e ->
            engine.onEvent(e)
        }.start()
    }

    private val bridgeProtocol = BridgeProtocol(capabilities, kill::isActive, apiLog, hermesTasks::noteCall, advertised::list) { bridgeToken }
    private val bridge = BridgeServer(bridgeProtocol)
    // Remote Hermes: the phone dials out to the relay and serves the very same protocol (token, kill switch, deny lists and audit included).
    val relayConnector: com.rishitgoklani.hermes_front_mobile.domain.remote.RelayConnector = com.rishitgoklani.hermes_front_mobile.data.remote.OkHttpRelayConnector()
    val handleBridgeLine: suspend (String) -> String = bridgeProtocol::handle
    private val reverseBridge = com.rishitgoklani.hermes_front_mobile.domain.remote.ReverseBridge(
        kotlinx.coroutines.flow.combine(settings.remote, settings.bridgeToken) { r, t -> if (r.relayEnabled) com.rishitgoklani.hermes_front_mobile.domain.remote.RelayTarget(r.relayUrl, t, r.allowPrivateCleartext) else null },
        relayConnector, handleBridgeLine, note = { event, detail -> audit.record("remote_bridge", detail, event) })
    val relayStatus: StateFlow<com.rishitgoklani.hermes_front_mobile.domain.remote.LinkStatus> = reverseBridge.status
    init { scope.launch { reverseBridge.run() } }
    fun startBridge() = runCatching { bridge.start() }.onFailure { android.util.Log.w("DeskbotBridge", "start failed: ${it.message}") }
    init { scope.launch { voiceFlow.collect { hermesPersona = com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.LiveVoiceStyle.persona(it); activePersona?.let { p -> applyTtsVoice(p) } } } }
    /** "Hear it" on the Avatars screen: a sample through Android TTS in [profile]'s voice, then the normal voice again. */
    private fun previewVoice(profile: com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile, text: String) {
        scope.launch { tts.setVoice(com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.TtsVoice.rate(1f, profile), com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.TtsVoice.pitch(1f, profile)); tts.stop(); tts.enqueue(text); tts.awaitDone(); activePersona?.let { applyTtsVoice(it) } }
    }
    fun restorePersona() { scope.launch { applyPersona(personas.active()) } }

    private val http = OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).build()
    val debugSource = DebugSource { kotlinx.coroutines.withContext(Dispatchers.IO) {
        val cfg = current
        val health = runCatching { com.rishitgoklani.hermes_front_mobile.data.remote.SecureRoute.prepare(http, Request.Builder().url(cfg.baseUrl.trimEnd('/') + "/health").build(), cfg.allowPrivateCleartext).let { r -> r.client.newCall(r.request).execute().use { it.takeIf { res -> res.isSuccessful }?.body?.string() } } }.getOrNull()
        val version = health?.let { Regex(""""version":\s*"([^"]+)"""").find(it)?.groupValues?.get(1) }.orEmpty()
        val tail = runCatching { com.rishitgoklani.hermes_front_mobile.data.shell.TailLines.read(File(app.filesDir, "audit.log"), 40).reversed() }.getOrDefault(emptyList())
        DebugSnapshot(health != null, version, advertised.list().size, tail, if (bridgeToken.isEmpty()) "bridge token not set" else "")
    } }

    private val testConnection by lazy { com.rishitgoklani.hermes_front_mobile.domain.remote.TestRemoteConnection(com.rishitgoklani.hermes_front_mobile.data.remote.HttpHermesProbe(), relayConnector, handleBridgeLine) }
    fun connectHermesViewModel(owner: ViewModelStoreOwner): com.rishitgoklani.hermes_front_mobile.ui.connect.ConnectHermesViewModel = vm(owner) { com.rishitgoklani.hermes_front_mobile.ui.connect.ConnectHermesViewModel(settings, { c, t -> testConnection(c, t) }, relayStatus) }
    val phoneAccess = com.rishitgoklani.hermes_front_mobile.data.setup.AndroidPhoneAccess(app)
    fun phoneSetupViewModel(owner: ViewModelStoreOwner): com.rishitgoklani.hermes_front_mobile.ui.setup.PhoneSetupViewModel = vm(owner) { com.rishitgoklani.hermes_front_mobile.ui.setup.PhoneSetupViewModel(phoneAccess, rootAccess) }
    fun voiceViewModel(owner: ViewModelStoreOwner): VoiceViewModel = vm(owner) { VoiceViewModel(runVoiceTurn, face::apply) }
    fun chatViewModel(owner: ViewModelStoreOwner): ChatViewModel = vm(owner) { ChatViewModel(hermes, face::apply) }
    fun liveSettingsViewModel(owner: ViewModelStoreOwner): com.rishitgoklani.hermes_front_mobile.ui.settings.LiveSettingsViewModel = vm(owner) { com.rishitgoklani.hermes_front_mobile.ui.settings.LiveSettingsViewModel(liveSettings) }
    fun settingsViewModel(owner: ViewModelStoreOwner): SettingsViewModel = vm(owner) { SettingsViewModel(settings, com.rishitgoklani.hermes_front_mobile.ui.settings.AboutInfo(BuildConfig.VERSION_NAME, BuildConfig.BUILD_TYPE)) }
    fun onboardingViewModel(owner: ViewModelStoreOwner): com.rishitgoklani.hermes_front_mobile.ui.onboarding.OnboardingViewModel = vm(owner) { com.rishitgoklani.hermes_front_mobile.ui.onboarding.OnboardingViewModel(settings, debugSource) }
    fun debugViewModel(owner: ViewModelStoreOwner): DebugViewModel = vm(owner) { DebugViewModel(debugSource, crashLog, apiLog) }
    fun avatarLibraryViewModel(owner: ViewModelStoreOwner): com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarLibraryViewModel = vm(owner) { com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarLibraryViewModel(avatarCatalog, avatarInstaller, avatarLibrary, avatarSlot, selectAvatar, removeAvatar, avatarVoices, ::previewVoice) }
    fun avatarCarouselViewModel(owner: ViewModelStoreOwner): com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarCarouselViewModel = vm(owner) {
        val am = app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        com.rishitgoklani.hermes_front_mobile.ui.avatar.AvatarCarouselViewModel(avatarLibrary, avatarSlot, avatarFiles, cycleAvatar, ::proveLater, avatarSnapshots, { android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.lowMemory }, log = { android.util.Log.d("DeskbotAvatar", it) }, nativeGl = nativeGlSwitch)
    }

    private inline fun <reified T : ViewModel> vm(owner: ViewModelStoreOwner, crossinline create: () -> T): T =
        ViewModelProvider(owner, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <V : ViewModel> create(modelClass: Class<V>): V = create() as V
        })[T::class.java]
}

class DeskbotApp : Application() {
    lateinit var container: AppContainer
    /** Created before anything else so even a crash while the container is built is recorded. */
    val crashLog by lazy { com.rishitgoklani.hermes_front_mobile.domain.diagnostics.CrashLog(com.rishitgoklani.hermes_front_mobile.data.FileCrashStore(File(filesDir, "last_crash.txt"))) }

    /** Records the crash (time, thread, stack, version; credentials redacted) to filesDir, then lets the previous handler finish the job. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            crashLog.record(thread.name, error, "${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_TYPE})", System.currentTimeMillis())
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onCreate() {
        super.onCreate(); StartupTrace.mark("appOnCreate"); installCrashHandler()
        container = StartupTrace.span("container") { AppContainer(this, crashLog) }
        registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = container.trimmer.onTrimLevel(level)
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
            @Deprecated("Replaced by onTrimMemory") override fun onLowMemory() = container.trimmer.trim(com.rishitgoklani.hermes_front_mobile.domain.memory.MemoryPressure.Critical)
        })
        StartupTrace.span("bridge") { container.startBridge() }; container.restorePersona(); container.startTaskNews(); StartupTrace.span("sensing") { container.startSensing() }
        StartupTrace.mark("appReady")
    }
}
