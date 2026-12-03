package com.rishitgoklani.hermes_front_mobile.domain.live

import com.rishitgoklani.hermes_front_mobile.domain.BotState
import com.rishitgoklani.hermes_front_mobile.domain.CameraFacing
import com.rishitgoklani.hermes_front_mobile.domain.VoiceEvent
import com.rishitgoklani.hermes_front_mobile.domain.behavior.RunCapability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import com.rishitgoklani.hermes_front_mobile.testing.FakeLiveAudioIn
import com.rishitgoklani.hermes_front_mobile.testing.FakeLiveAudioOut
import com.rishitgoklani.hermes_front_mobile.testing.FakeLiveSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException

private inline fun <reified T : Throwable> failsWith(block: () -> Unit): T { try { block() } catch (e: Throwable) { if (e is T) return e; throw e }; throw AssertionError("expected ${T::class.simpleName}") }

@OptIn(ExperimentalCoroutinesApi::class)
class RunLiveSessionTest {
    private class Rig(val scope: TestScope, val settings: LiveSettings = LiveSettings(enabled = true, apiKey = "k", idleSeconds = 25), denied: () -> String? = { null }, camera: Boolean = true, appState: kotlinx.coroutines.flow.Flow<com.rishitgoklani.hermes_front_mobile.domain.appstate.StateUpdate>? = null, voice: com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile? = null, voiceChanges: kotlinx.coroutines.flow.Flow<com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile?>? = null) {
        val session = FakeLiveSession(); val mic = FakeLiveAudioIn(); val speaker = FakeLiveAudioOut(); val audit = com.rishitgoklani.hermes_front_mobile.testing.FakeAuditLog()
        private val registry = CapabilityRegistry(listOf(Capability("battery", "Battery", executor = { ActionResult.completed("85 percent") })))
        val tools = LiveToolBridge(registry, RunCapability(registry), setOf("battery"), denied = denied)
        val events = mutableListOf<VoiceEvent>()
        private val shot: suspend (CameraFacing) -> ByteArray = { f -> byteArrayOf((if (f == CameraFacing.Back) 9 else 1).toByte()) }
        val run = RunLiveSession(session, mic, speaker, tools, { settings }, { "be brief" },
            frame = if (camera) shot else null, clock = { scope.testScheduler.currentTime }, audit = audit, halfDuplexTailMs = 350, appState = appState, voice = { voice }, voiceChanges = voiceChanges)
        lateinit var job: Job
        var failure: Throwable? = null
        fun start(keepAlive: Boolean = false) { job = scope.backgroundScope.launch { try { run(keepAlive).collect { events += it } } catch (e: java.io.IOException) { failure = e } }; scope.testScheduler.runCurrent() }
        val states get() = events.filterIsInstance<VoiceEvent.State>().map { it.state }
    }

    private val call = { id: String, name: String, args: JsonObject -> LiveEvent.ToolCall(listOf(LiveCall(id, name, args))) }
    private val none = JsonObject(emptyMap())

    @Test fun opensWithTheModelVoicePromptAndTools() = runTest {
        val r = Rig(this).also { it.start() }
        val cfg = r.session.opened.single()
        assertEquals("gemini-3.8-live", cfg.model); assertEquals("Kore", cfg.voice); assertEquals("be brief", cfg.systemInstruction)
        assertEquals(setOf("battery", "end_conversation", "look"), cfg.tools.map { it.name }.toSet())
        assertEquals(listOf(BotState.Thinking, BotState.Listening), r.states)
    }

    private val heavy = com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfiles.of(com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceArchetype.HeavyCharacter, "a", "Kore")

    @Test fun theAvatarsVoicePitchAndStyleReachTheSession() = runTest {
        val r = Rig(this, voice = heavy).also { it.start() }
        val cfg = r.session.opened.single()
        assertEquals(heavy.liveVoice, cfg.voice); assertTrue(cfg.systemInstruction.contains("YOUR VOICE")); assertEquals(listOf(heavy.livePitch), r.speaker.pitches)
    }

    @Test fun switchingTheMatchOffKeepsTheSettingsVoice() = runTest {
        val r = Rig(this, settings = LiveSettings(enabled = true, apiKey = "k", matchAvatarVoice = false), voice = heavy).also { it.start() }
        assertEquals("Kore", r.session.opened.single().voice); assertEquals(listOf(1f), r.speaker.pitches)
    }

    @Test fun anAvatarSwitchMidConversationChangesThePitchAndTellsTheModel() = runTest {
        val changes = kotlinx.coroutines.flow.MutableSharedFlow<com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile?>(extraBufferCapacity = 4)
        val r = Rig(this, voiceChanges = changes).also { it.start() }
        changes.tryEmit(heavy); testScheduler.runCurrent()
        assertEquals(heavy.livePitch, r.speaker.pitches.last()); assertTrue(r.session.contexts.any { it.startsWith("[app state: voice]") }); assertEquals(1, r.session.opened.size)
    }

    private fun up(sec: String, t: String) = com.rishitgoklani.hermes_front_mobile.domain.appstate.StateUpdate(sec, t)

    @Test fun appStateChangesAreSentToTheModelWithoutAskingForAReply() = runTest {
        val state = kotlinx.coroutines.flow.MutableSharedFlow<com.rishitgoklani.hermes_front_mobile.domain.appstate.StateUpdate>(replay = 1)
        state.tryEmit(up("face", "face is eyes"))
        val r = Rig(this, appState = state).also { it.start() }
        assertEquals(listOf("[app state: face] face is eyes"), r.session.contexts)
        state.emit(up("face", "face is avatar")); runCurrent()
        assertEquals(listOf("[app state: face] face is eyes", "[app state: face] face is avatar"), r.session.contexts)
        assertTrue(r.session.texts.isEmpty())
    }

    @Test fun theLatestStateOfEverySectionIsResentAfterAReconnect() = runTest {
        val r = Rig(this, appState = kotlinx.coroutines.flow.flowOf(up("face", "old"), up("face", "avatar"), up("screen", "home"))).also { it.start() }
        r.session.contexts.clear()
        r.session.emit(LiveEvent.Closed("drop", true)); advanceTimeBy(1_000); runCurrent()
        assertEquals(2, r.session.opened.size)
        assertEquals(listOf("[app state: face] avatar", "[app state: screen] home"), r.session.contexts)
    }

    @Test fun whatTheUserSaysNeverSetsTheFaceBehindTheModelsBack() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(LiveEvent.InputText("you messed up, bad bot")); runCurrent(); advanceTimeBy(300)
        r.session.emit(LiveEvent.AudioOut(byteArrayOf(1)), LiveEvent.OutputText("Hmph.")); runCurrent()
        assertTrue(r.events.none { it is VoiceEvent.Expression })
    }

    @Test fun withoutACameraThereIsNoLookTool() = runTest {
        val r = Rig(this, camera = false).also { it.start() }
        assertTrue(r.session.opened.single().tools.none { it.name == "look" })
    }

    @Test fun microphoneAudioIsForwarded() = runTest {
        val r = Rig(this, LiveSettings(enabled = true, apiKey = "k", halfDuplex = false)).also { it.start() }
        r.mic.mic.emit(byteArrayOf(1, 2)); runCurrent()
        assertEquals(1, r.session.audio.size)
    }

    @Test fun speechPlaysAsItArrivesAndFirstAudioLatencyIsReported() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(LiveEvent.InputText("hello there")); runCurrent(); advanceTimeBy(300)
        r.session.emit(LiveEvent.AudioOut(byteArrayOf(5, 5)), LiveEvent.OutputText("Hi!")); runCurrent()
        assertEquals(1, r.speaker.played.size)
        assertTrue(r.events.contains(VoiceEvent.Heard("hello there")))
        assertTrue(r.events.contains(VoiceEvent.ReplyDelta("Hi!")))
        assertTrue(BotState.Speaking in r.states)
        assertEquals(300, r.events.filterIsInstance<VoiceEvent.Timing>().single().timing.firstSentenceMs)
    }

    @Test fun userBargeInFlushesQueuedSpeech() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(LiveEvent.AudioOut(byteArrayOf(1)), LiveEvent.Interrupted); runCurrent()
        assertEquals(1, r.speaker.flushes)
        assertEquals(BotState.Listening, r.states.last())
    }

    @Test fun toolCallsRunOnThePhoneAndAreAnswered() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(call("c1", "battery", none)); runCurrent()
        val res = r.session.toolResponses.single()
        assertEquals("c1", res.id); assertEquals("85 percent", res.response["message"]!!.jsonPrimitive.content)
        assertTrue(BotState.Working in r.states)
    }

    @Test fun killSwitchStopsToolCallsFromRunning() = runTest {
        val r = Rig(this, denied = { "Kill switch active" }).also { it.start() }
        r.session.emit(call("c1", "battery", none)); runCurrent()
        assertEquals(ActionResult.DENIED, r.session.toolResponses.single().response["status"]!!.jsonPrimitive.content)
    }

    @Test fun lookSendsACameraFrameAndAnswers() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(call("l1", "look", buildJsonObject { put("facing", JsonPrimitive("back")) })); runCurrent()
        assertEquals(9, r.session.frames.single()[0].toInt())
        assertEquals("completed", r.session.toolResponses.single().response["status"]!!.jsonPrimitive.content)
    }

    @Test fun endConversationFinishesAfterTheGoodbyeIsSpoken() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(call("e1", "end_conversation", none), LiveEvent.AudioOut(byteArrayOf(1))); runCurrent()
        assertTrue(r.job.isActive)
        r.session.emit(LiveEvent.TurnComplete); runCurrent(); advanceTimeBy(3_000); runCurrent()
        assertTrue(r.job.isCompleted)
        assertEquals(BotState.Idle, r.states.last())
        assertTrue(r.session.closes >= 1)
    }

    @Test fun silenceEndsTheConversation() = runTest {
        val r = Rig(this).also { it.start() }
        advanceTimeBy(24_000); runCurrent(); assertTrue(r.job.isActive)
        advanceTimeBy(2_000); runCurrent(); assertTrue(r.job.isCompleted)
    }

    @Test fun speakingKeepsTheConversationAlive() = runTest {
        val r = Rig(this).also { it.start() }
        r.speaker.setPlaying(true)
        advanceTimeBy(60_000); runCurrent(); assertTrue(r.job.isActive)
    }

    @Test fun halfDuplexMutesTheMicWhileTheBotTalksAndShortlyAfter() = runTest {
        val r = Rig(this).also { it.start() }
        r.speaker.setPlaying(true); r.mic.mic.emit(byteArrayOf(1)); runCurrent()
        r.speaker.setPlaying(false); r.mic.mic.emit(byteArrayOf(2)); runCurrent()
        assertEquals(0, r.session.audio.size)
        advanceTimeBy(400); r.mic.mic.emit(byteArrayOf(3)); runCurrent()
        assertEquals(1, r.session.audio.size)
    }

    @Test fun reconnectsWithTheResumptionHandleWhenTheServerClosesCleanly() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(LiveEvent.Resumable("h1"), LiveEvent.Closed("goaway", error = false)); runCurrent(); advanceTimeBy(1_000); runCurrent()
        assertEquals(listOf(null, "h1"), r.session.opened.map { it.resumeHandle })
        assertTrue(r.job.isActive)
    }

    private suspend fun TestScope.drop(r: Rig, reason: String = "server went away", error: Boolean = false) {
        r.session.emit(LiveEvent.Closed(reason, error)); runCurrent(); advanceTimeBy(5_000); runCurrent()
    }

    @Test fun aCloseWithoutAHandleStartsAFreshSessionInsteadOfEndingTheConversation() = runTest {
        val r = Rig(this).also { it.start() }
        drop(r)
        assertEquals(listOf<String?>(null, null), r.session.opened.map { it.resumeHandle })
        assertTrue(r.job.isActive); assertEquals("Connection dropped, starting a new session…", r.run.notice.value!!.text)
    }

    @Test fun itGivesUpOnceTheReconnectBudgetIsSpentAndRecordsWhy() = runTest {
        val r = Rig(this).also { it.start() }
        repeat(5) { drop(r) }
        assertTrue(r.job.isCompleted); assertEquals(5, r.session.opened.size) // the first open plus four retries
        assertTrue("server closed: server went away" in r.audit.entries.single().second)
    }

    @Test fun aLongHealthyStretchEarnsAFreshReconnectBudget() = runTest {
        val r = Rig(this, LiveSettings(enabled = true, apiKey = "k", idleSeconds = 300)).also { it.start() }
        repeat(4) { drop(r) }
        assertEquals(5, r.session.opened.size)
        advanceTimeBy(61_000); runCurrent()
        drop(r)
        assertTrue(r.job.isActive); assertEquals(6, r.session.opened.size)
    }

    @Test fun anErrorCloseBeyondTheBudgetSurfacesTheServersReasonToo() = runTest {
        val r = Rig(this).also { it.start() }
        repeat(5) { drop(r, "server exploded", error = true) }
        assertEquals("server exploded", r.failure?.message); assertEquals("Stopped: server exploded", r.run.notice.value!!.text)
        assertEquals("failed", r.audit.entries.single().third)
    }

    @Test fun aQuotaErrorStopsAtOnceWithAClearNoticeInsteadOfRetrying() = runTest {
        val r = Rig(this).also { it.start() }
        drop(r, "HTTP 429 RESOURCE_EXHAUSTED", error = true)
        assertEquals(1, r.session.opened.size); assertTrue(r.job.isCompleted)
        assertTrue("quota" in r.run.notice.value!!.text.lowercase())
    }

    @Test fun aRejectedKeyStopsAtOnceAndPointsAtSettings() = runTest {
        val r = Rig(this).also { it.start() }
        drop(r, "API key not valid", error = true)
        assertEquals(1, r.session.opened.size); assertTrue("Settings" in r.run.notice.value!!.text)
    }

    @Test fun aNetworkDropIsStillRetried() = runTest {
        val r = Rig(this).also { it.start() }
        drop(r, "Unable to resolve host", error = true)
        assertEquals(2, r.session.opened.size); assertTrue(r.job.isActive)
    }

    @Test fun aMicrophoneTakenAwayBrieflyIsReopenedAndTheConversationContinues() = runTest {
        val r = Rig(this).also { it.mic.failures = 2; it.start() }
        assertEquals("Microphone interrupted, reconnecting…", r.run.notice.value!!.text)
        advanceTimeBy(1_500); runCurrent()
        assertEquals(3, r.mic.opens); assertTrue(r.job.isActive)
    }

    @Test fun aMicrophoneThatNeverComesBackEndsTheSessionWithAClearError() = runTest {
        val r = Rig(this).also { it.mic.failures = 99; it.start() }
        advanceTimeBy(20_000); runCurrent()
        assertTrue(r.job.isCompleted); assertTrue(r.failure!!.message!!.startsWith("microphone unavailable"))
    }

    @Test fun silenceEndsAWakeWordConversationAndTellsTheUser() = runTest {
        val r = Rig(this).also { it.start() }
        advanceTimeBy(26_000); runCurrent()
        assertTrue(r.job.isCompleted)
        assertTrue("Stopped listening after 25 s" in r.run.notice.value!!.text); assertTrue("idle" in r.audit.entries.single().second)
    }

    @Test fun aConversationStartedByTapStaysOpenThroughSilence() = runTest {
        val r = Rig(this).also { it.start(keepAlive = true) }
        advanceTimeBy(10 * 60_000L); runCurrent()
        assertTrue(r.job.isActive)
    }

    @Test fun goodbyeIsRecordedAsTheReason() = runTest {
        val r = Rig(this).also { it.start() }
        r.session.emit(call("e1", "end_conversation", none)); runCurrent(); r.session.emit(LiveEvent.TurnComplete); runCurrent(); advanceTimeBy(3_000); runCurrent()
        assertTrue("goodbye" in r.audit.entries.single().second)
    }

    @Test fun beingStoppedIsRecordedAsCancelled() = runTest {
        val r = Rig(this).also { it.start() }
        r.job.cancel(); runCurrent()
        assertTrue("cancelled" in r.audit.entries.single().second)
    }

    @Test fun refusesToStartWithoutAnApiKey() = runTest {
        val rig = Rig(this, LiveSettings(enabled = true, apiKey = ""))
        failsWith<IllegalArgumentException> { rig.run().toList() }
        assertTrue("add an API key" in rig.run.notice.value!!.text)
    }

    @Test fun aRejectedSetupSurfacesTheServerMessage() = runTest {
        val rig = Rig(this); rig.session.openError = IOException("API key not valid")
        val e = failsWith<IOException> { rig.run().toList() }
        assertEquals("API key not valid", e.message)
        assertTrue(rig.session.closes >= 1)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RunLiveSessionLogTest {
    @Test fun aSpokenExchangeBecomesOneTurnEntry() = runTest {
        val log = com.rishitgoklani.hermes_front_mobile.domain.diagnostics.InMemoryApiLog(clock = { currentTime })
        val session = FakeLiveSession(); val registry = CapabilityRegistry()
        val run = RunLiveSession(session, FakeLiveAudioIn(), FakeLiveAudioOut(), LiveToolBridge(registry, RunCapability(registry), emptySet()), { LiveSettings(enabled = true, apiKey = "k") }, { "p" }, clock = { currentTime }, log = log)
        val job = backgroundScope.launch { run().collect { } }; runCurrent()
        session.emit(LiveEvent.InputText("what time is it"), LiveEvent.OutputText("It is "), LiveEvent.OutputText("noon.")); runCurrent()
        assertEquals(com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiStatus.Pending, log.entries.value.single().status)
        session.emit(LiveEvent.TurnComplete); runCurrent()
        val e = log.entries.value.single()
        assertEquals("what time is it", e.request); assertEquals("It is noon.", e.response)
        assertEquals(com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiStatus.Ok, e.status); assertTrue(job.isActive)
    }

    @Test fun anInterruptedAnswerIsMarkedAsSuch() = runTest {
        val log = com.rishitgoklani.hermes_front_mobile.domain.diagnostics.InMemoryApiLog(clock = { currentTime })
        val session = FakeLiveSession(); val registry = CapabilityRegistry()
        val run = RunLiveSession(session, FakeLiveAudioIn(), FakeLiveAudioOut(), LiveToolBridge(registry, RunCapability(registry), emptySet()), { LiveSettings(enabled = true, apiKey = "k") }, { "p" }, clock = { currentTime }, log = log)
        backgroundScope.launch { run().collect { } }; runCurrent()
        session.emit(LiveEvent.InputText("tell a story"), LiveEvent.OutputText("Once"), LiveEvent.Interrupted); runCurrent()
        assertTrue(log.entries.value.single().response.endsWith("[interrupted]"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RunLiveSessionActivityTest {
    private fun pcm(level: Int) = ByteArray(640) { if (it % 2 == 0) (level and 0xff).toByte() else (level shr 8).toByte() }
    private class Rig(scope: TestScope, halfDuplex: Boolean = false) {
        val session = FakeLiveSession(); val mic = FakeLiveAudioIn(); val speaker = FakeLiveAudioOut()
        private val registry = CapabilityRegistry()
        val run = RunLiveSession(session, mic, speaker, LiveToolBridge(registry, RunCapability(registry), emptySet()), { LiveSettings(enabled = true, apiKey = "k", halfDuplex = halfDuplex) }, { "p" }, clock = { scope.testScheduler.currentTime })
        lateinit var job: Job
        fun start(scope: TestScope) { job = scope.backgroundScope.launch { run().collect { } }; scope.testScheduler.runCurrent() }
    }

    @Test fun activeOnlyWhileTheConversationRuns() = runTest {
        val r = Rig(this); assertTrue(!r.run.active.value)
        r.start(this); assertTrue(r.run.active.value)
        r.job.cancel(); runCurrent()
        assertTrue(!r.run.active.value); assertEquals(0f, r.run.micLevel.value, 0f)
        assertTrue("cancelling must also close the socket", r.session.closes >= 1)
    }

    @Test fun micLevelFollowsHowLoudTheUserIs() = runTest {
        val r = Rig(this).also { it.start(this) }
        r.mic.mic.emit(pcm(0)); runCurrent(); assertEquals(0f, r.run.micLevel.value, 0f)
        r.mic.mic.emit(pcm(6000)); runCurrent(); assertTrue(r.run.micLevel.value > 0.5f)
    }

    @Test fun micLevelReadsZeroWhileTheBotTalksInHalfDuplex() = runTest {
        val r = Rig(this, halfDuplex = true).also { it.start(this) }
        r.mic.mic.emit(pcm(6000)); runCurrent(); assertTrue(r.run.micLevel.value > 0.5f)
        r.speaker.setPlaying(true); r.mic.mic.emit(pcm(6000)); runCurrent()
        assertEquals(0f, r.run.micLevel.value, 0f)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RunLiveSessionToolScopeTest {
    private fun rig(scope: TestScope, all: Boolean, promptSeen: MutableList<Boolean>): FakeLiveSession {
        val session = FakeLiveSession()
        val registry = CapabilityRegistry(listOf(Capability("battery", "b", executor = { ActionResult.completed("ok") }), Capability("torch", "t", executor = { ActionResult.completed("ok") })))
        val run = RunLiveSession(session, FakeLiveAudioIn(), FakeLiveAudioOut(), LiveToolBridge(registry, RunCapability(registry), setOf("battery")), { LiveSettings(enabled = true, apiKey = "k", allTools = all) },
            { a -> promptSeen += a; "p" }, clock = { scope.testScheduler.currentTime })
        scope.backgroundScope.launch { run().collect { } }; scope.testScheduler.runCurrent()
        return session
    }

    @Test fun withAllToolsOnEveryToolIsDeclaredAndThePromptKnowsSkillsAreOn() = runTest {
        val seen = mutableListOf<Boolean>(); val s = rig(this, true, seen)
        assertEquals(setOf("battery", "torch", "end_conversation", "look").minus("look"), s.opened.single().tools.map { it.name }.toSet())
        assertEquals(listOf(true), seen)
    }

    @Test fun inLeanModeOnlyTheEssentialToolsAreDeclared() = runTest {
        val seen = mutableListOf<Boolean>(); val s = rig(this, false, seen)
        assertEquals(setOf("battery", "end_conversation"), s.opened.single().tools.map { it.name }.toSet())
        assertEquals(listOf(false), seen)
    }

    private class TaskRig(scope: TestScope, busy: () -> Boolean = { false }) {
        val news = com.rishitgoklani.hermes_front_mobile.testing.FakeTaskNews()
        val session = FakeLiveSession(); val speaker = FakeLiveAudioOut()
        private val registry = CapabilityRegistry(emptyList())
        val run = RunLiveSession(session, FakeLiveAudioIn(), speaker, LiveToolBridge(registry, RunCapability(registry), emptySet()), { LiveSettings(enabled = true, apiKey = "k", idleSeconds = 25) }, { "p" },
            clock = { scope.testScheduler.currentTime }, taskNews = news, delegatedWork = busy)
        var ended = false
        init { scope.backgroundScope.launch { run().collect { }; ended = true }; scope.testScheduler.runCurrent() }
    }

    @Test fun hermesProgressIsASilentNoteAndAnOutcomeOrQuestionIsSentAsText() = runTest {
        val r = TaskRig(this)
        r.news.emit(TaskEvent.Progress("t1", "Hermes opened Chrome.")); r.news.emit(TaskEvent.Question("t1", "Pay 40?")); r.news.emit(TaskEvent.Finished("t2", "Done.")); runCurrent()
        assertEquals(listOf("[hermes task t1] Hermes opened Chrome."), r.session.contexts)
        assertEquals(2, r.session.texts.size); assertTrue("Pay 40?" in r.session.texts[0] && "mode=reply" in r.session.texts[0]); assertTrue("Done." in r.session.texts[1])
    }

    @Test fun newsCountsAsToldOnlyAfterTheModelAnswersIt() = runTest {
        val r = TaskRig(this); val done = TaskEvent.Finished("t1", "Done.")
        r.news.emit(done); runCurrent()
        assertEquals(listOf<TaskEvent>(done), r.news.pending())
        r.session.emit(LiveEvent.TurnComplete); runCurrent()
        assertEquals("an empty turn did not tell the user anything", listOf<TaskEvent>(done), r.news.pending())
        r.session.emit(LiveEvent.OutputText("Hermes is done."), LiveEvent.TurnComplete); runCurrent()
        assertEquals(listOf<TaskEvent>(done), r.news.told); assertTrue(r.news.pending().isEmpty())
    }

    @Test fun newsWaitsForAnAnswerUnderWayInsteadOfCuttingItOff() = runTest {
        val r = TaskRig(this); val done = TaskEvent.Finished("t1", "Done.")
        r.session.emit(LiveEvent.InputText("what time is it"), LiveEvent.AudioOut(byteArrayOf(1))); runCurrent()
        r.news.emit(done); runCurrent()
        assertTrue("nothing is sent while the bot is mid-answer", r.session.texts.isEmpty())
        r.session.emit(LiveEvent.OutputText("It is noon."), LiveEvent.TurnComplete); runCurrent()
        assertTrue("Done." in r.session.texts.single())
        assertEquals("not told yet", listOf<TaskEvent>(done), r.news.pending())
        r.session.emit(LiveEvent.OutputText("And Hermes is done."), LiveEvent.TurnComplete); runCurrent()
        assertTrue(r.news.pending().isEmpty()); assertEquals(1, r.session.texts.size)
    }

    @Test fun newsHeldBackAlsoGoesOutAfterTheUserInterrupts() = runTest {
        val r = TaskRig(this)
        r.session.emit(LiveEvent.AudioOut(byteArrayOf(1))); runCurrent()
        r.news.emit(TaskEvent.Question("t1", "Pay 40?")); runCurrent()
        r.session.emit(LiveEvent.Interrupted); runCurrent()
        assertTrue("Pay 40?" in r.session.texts.single())
    }

    @Test fun newsThatArrivesWhileTheConnectionIsDownIsSentAfterTheReconnect() = runTest {
        val r = TaskRig(this)
        r.session.emit(LiveEvent.Resumable("h"), LiveEvent.Closed("network", error = true)); runCurrent()
        r.news.emit(TaskEvent.Question("t1", "Pay 40?")); runCurrent()
        assertTrue("nothing is sent into a dead socket", r.session.texts.isEmpty())
        advanceTimeBy(2_000); runCurrent()
        assertEquals(2, r.session.opened.size); assertTrue("Pay 40?" in r.session.texts.single())
    }

    @Test fun newsSentButNeverSpokenBeforeADropIsSentAgain() = runTest {
        val r = TaskRig(this)
        r.news.emit(TaskEvent.Finished("t1", "Done.")); runCurrent()
        r.session.emit(LiveEvent.Resumable("h"), LiveEvent.Closed("network", error = true)); runCurrent(); advanceTimeBy(2_000); runCurrent()
        assertEquals(2, r.session.texts.size)
    }

    @Test fun newsAlreadyWaitingWhenTheConversationOpensIsTold() = runTest {
        val news = com.rishitgoklani.hermes_front_mobile.testing.FakeTaskNews()
        news.untold += TaskEvent.Finished("t0", "Booked.")
        val session = FakeLiveSession(); val registry = CapabilityRegistry()
        val run = RunLiveSession(session, FakeLiveAudioIn(), FakeLiveAudioOut(), LiveToolBridge(registry, RunCapability(registry), emptySet()), { LiveSettings(enabled = true, apiKey = "k") }, { "p" }, clock = { testScheduler.currentTime }, taskNews = news)
        backgroundScope.launch { run(keepAlive = true).collect { } }; runCurrent()
        assertTrue("Booked." in session.texts.single())
    }

    @Test fun theUsersSpeechIsReportedSoAWaitingQuestionCanBeAnswered() = runTest {
        val r = TaskRig(this); r.session.emit(LiveEvent.InputText("yes")); runCurrent()
        assertEquals(1, r.news.userSpoke)
    }

    @Test fun theConversationStaysOpenThroughSilenceWhileHermesIsWorking() = runTest {
        var working = true; val r = TaskRig(this) { working }
        advanceTimeBy(60_000); runCurrent(); assertTrue("still open while Hermes works", !r.ended)
        working = false; advanceTimeBy(30_000); runCurrent(); assertTrue("idle timeout resumes once Hermes is done", r.ended)
    }

    @Test fun aToolResultFrameIsSentToTheModelBeforeTheResponse() = runTest {
        val shot = Capability("screenshot", "s", executor = { ActionResult.completed("x", buildJsonObject { put("image_base64", JsonPrimitive(java.util.Base64.getEncoder().encodeToString(byteArrayOf(7, 8)))) }) })
        val reg = CapabilityRegistry(listOf(shot)); val session = FakeLiveSession()
        val run = RunLiveSession(session, FakeLiveAudioIn(), FakeLiveAudioOut(), LiveToolBridge(reg, RunCapability(reg), setOf("screenshot")), { LiveSettings(enabled = true, apiKey = "k") }, { "p" }, clock = { testScheduler.currentTime })
        backgroundScope.launch { run().collect { } }; runCurrent()
        session.emit(LiveEvent.ToolCall(listOf(LiveCall("c1", "screenshot", JsonObject(emptyMap()))))); runCurrent()
        assertEquals(1, session.frames.size); assertTrue(session.frames[0].contentEquals(byteArrayOf(7, 8))); assertEquals("completed", session.toolResponses.single().response["status"]!!.jsonPrimitive.content)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RunLiveSessionSilenceGateTest {
    private fun pcm(amp: Int) = ByteArray(1280).also { b -> for (i in 0 until 640) { val v = if (i % 2 == 0) amp else -amp; b[2 * i] = (v and 0xff).toByte(); b[2 * i + 1] = (v shr 8).toByte() } }
    private fun rig(scope: TestScope, gate: Boolean): Pair<FakeLiveSession, FakeLiveAudioIn> {
        val session = FakeLiveSession(); val mic = FakeLiveAudioIn(); val registry = CapabilityRegistry()
        val run = RunLiveSession(session, mic, FakeLiveAudioOut(), LiveToolBridge(registry, RunCapability(registry), emptySet()), { LiveSettings(enabled = true, apiKey = "k", halfDuplex = false, silenceGate = gate) }, { "p" }, clock = { scope.testScheduler.currentTime })
        scope.backgroundScope.launch { run(keepAlive = true).collect { } }; scope.testScheduler.runCurrent()
        return session to mic
    }

    @Test fun quietAudioStopsBeingUploadedAndTheStreamEndIsSentOnce() = runTest {
        val (session, mic) = rig(this, gate = true)
        repeat(10) { mic.mic.emit(pcm(6000)); runCurrent() }
        repeat(100) { mic.mic.emit(pcm(50)); runCurrent() }
        assertEquals(1, session.streamEnds); assertTrue("far fewer chunks than the 110 captured: ${session.audio.size}", session.audio.size < 50)
    }

    @Test fun withTheGateOffEverythingIsUploaded() = runTest {
        val (session, mic) = rig(this, gate = false)
        repeat(10) { mic.mic.emit(pcm(6000)); runCurrent() }
        repeat(100) { mic.mic.emit(pcm(50)); runCurrent() }
        assertEquals(110, session.audio.size); assertEquals(0, session.streamEnds)
    }

    @Test fun speakingAgainResumesTheUploadWithThePreRoll() = runTest {
        val (session, mic) = rig(this, gate = true)
        repeat(10) { mic.mic.emit(pcm(6000)); runCurrent() }
        repeat(100) { mic.mic.emit(pcm(50)); runCurrent() }
        val before = session.audio.size
        mic.mic.emit(pcm(6000)); runCurrent()
        assertTrue("pre-roll is uploaded with the first loud chunk", session.audio.size - before >= 10)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RunLiveSessionInterruptTest {
    private fun rig(scope: TestScope): Triple<RunLiveSession, FakeLiveSession, FakeLiveAudioOut> {
        val session = FakeLiveSession(); val speaker = FakeLiveAudioOut(); val registry = CapabilityRegistry()
        val run = RunLiveSession(session, FakeLiveAudioIn(), speaker, LiveToolBridge(registry, RunCapability(registry), emptySet()), { LiveSettings(enabled = true, apiKey = "k") }, { "p" }, clock = { scope.testScheduler.currentTime })
        scope.backgroundScope.launch { run(keepAlive = true).collect { } }; scope.testScheduler.runCurrent()
        return Triple(run, session, speaker)
    }

    @Test fun interruptingCutsThePlaybackAndDropsTheRestOfThatAnswerButKeepsTheConversation() = runTest {
        val (run, session, speaker) = rig(this)
        session.emit(LiveEvent.InputText("tell me a story"), LiveEvent.AudioOut(byteArrayOf(1))); runCurrent(); speaker.setPlaying(true)
        run.interrupt(); speaker.setPlaying(false)
        assertEquals(1, speaker.flushes)
        session.emit(LiveEvent.AudioOut(byteArrayOf(2))); runCurrent()
        assertEquals("later audio of the cut answer is not played", 1, speaker.played.size)
        session.emit(LiveEvent.TurnComplete, LiveEvent.InputText("thanks"), LiveEvent.AudioOut(byteArrayOf(3))); runCurrent()
        assertEquals("the next answer plays again", 2, speaker.played.size); assertTrue(run.active.value)
    }

    @Test fun interruptingWhileSilentDoesNothing() = runTest {
        val (run, _, speaker) = rig(this)
        run.interrupt(); assertEquals(0, speaker.flushes)
    }

    @Test fun theWaveSaysWhatATapDoes() {
        assertTrue("interrupt" in WaveModel.description(botSpeaking = true, userSpeaking = false))
        assertEquals("Listening. Tap to stop.", WaveModel.description(false, false))
    }

    @Test fun anInterruptDoesNotMuteTheNextConversation() = runTest {
        val (run, session, speaker) = rig(this)
        session.emit(LiveEvent.AudioOut(byteArrayOf(1))); runCurrent(); speaker.setPlaying(true); run.interrupt()
        // a new conversation on the same instance
        backgroundScope.launch { run(keepAlive = true).collect { } }; runCurrent()
        session.emit(LiveEvent.AudioOut(byteArrayOf(9))); runCurrent()
        assertTrue(speaker.played.any { it.contentEquals(byteArrayOf(9)) })
    }
}
