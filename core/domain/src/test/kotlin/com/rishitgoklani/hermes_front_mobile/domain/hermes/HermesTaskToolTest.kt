package com.rishitgoklani.hermes_front_mobile.domain.hermes

import com.rishitgoklani.hermes_front_mobile.domain.BotState
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.face.Reaction
import com.rishitgoklani.hermes_front_mobile.domain.presence.QuietContext
import com.rishitgoklani.hermes_front_mobile.testing.FakeHermesTaskGateway
import com.rishitgoklani.hermes_front_mobile.testing.FakeNotificationPoster
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HermesTaskToolTest {
    private fun args(vararg p: Pair<String, String>) = JsonObject(p.associate { it.first to JsonPrimitive(it.second) })

    @Test fun theToolIsDeclaredNonBlockingWithTheAgreedArguments() {
        val d = HermesTaskTool.create(DelegateToHermes(FakeHermesTaskGateway(), kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job()))).decl
        assertEquals("hermes_task", d.name); assertTrue(d.nonBlocking)
        val props = kotlinx.serialization.json.Json.parseToJsonElement(d.parametersJson!!).jsonObject["properties"]!!.jsonObject
        assertEquals(setOf("task", "mode", "task_id", "message"), props.keys)
        assertEquals(listOf("start", "reply", "status", "cancel"), props["mode"]!!.jsonObject["enum"].let { (it as kotlinx.serialization.json.JsonArray).map { e -> e.jsonPrimitive.content } })
    }

    @Test fun startIsAcceptedAtOnceWithATaskId() = runTest {
        val d = DelegateToHermes(FakeHermesTaskGateway { _, _ -> flow { CompletableDeferred<Unit>().await() } }, backgroundScope, newId = { "abc" })
        val r = HermesTaskTool.handle(d, args("task" to "order shoes")); runCurrent()
        assertEquals(ActionResult.ACCEPTED, r.status); assertEquals("abc", r.data!!["task_id"]!!.jsonPrimitive.content)
        assertEquals("Task abc is running", HermesTaskTool.handle(d, args("mode" to "status", "task_id" to "abc")).message)
        assertEquals(ActionResult.COMPLETED, HermesTaskTool.handle(d, args("mode" to "cancel")).status)
    }

    @Test fun badCallsFailPlainly() = runTest {
        val d = DelegateToHermes(FakeHermesTaskGateway(), backgroundScope)
        assertEquals(ActionResult.FAILED, HermesTaskTool.handle(d, args()).status); assertEquals(ActionResult.FAILED, HermesTaskTool.handle(d, args("mode" to "dance")).status)
        assertEquals(ActionResult.FAILED, HermesTaskTool.handle(d, args("mode" to "reply", "task_id" to "x", "message" to "y")).status)
    }

    @Test fun questionsAndOutcomesAreSpokenButProgressIsSilent() {
        assertTrue(HermesTaskTool.speak(TaskEvent.Question("a", "ok?"))); assertTrue(HermesTaskTool.speak(TaskEvent.Finished("a", "x"))); assertTrue(HermesTaskTool.speak(TaskEvent.Failed("a", "x")))
        assertTrue(!HermesTaskTool.speak(TaskEvent.Progress("a", "x")))
        assertTrue("mode=reply, task_id=a" in HermesTaskTool.note(TaskEvent.Question("a", "Pay?")))
    }

    @Test fun theTasksSectionReportsWhatHermesIsDoing() = runTest {
        val d = DelegateToHermes(FakeHermesTaskGateway { _, _ -> flow { CompletableDeferred<Unit>().await() } }, backgroundScope, newId = { "abc" })
        val p = TasksStateProvider(d); assertEquals("tasks", p.section)
        assertEquals(false, p.snapshot()["running"]!!.jsonPrimitive.content.toBoolean())
        d.start("find shoes"); runCurrent()
        assertEquals(true, p.snapshot()["running"]!!.jsonPrimitive.content.toBoolean())
    }

    private class Rig(scope: kotlinx.coroutines.CoroutineScope, live: Boolean = false, val front: Boolean = true, val ctx: QuietContext = QuietContext()) {
        val events = com.rishitgoklani.hermes_front_mobile.testing.FakeTaskNews(); val liveOpen = kotlinx.coroutines.flow.MutableStateFlow(live)
        val poster = FakeNotificationPoster(); val said = mutableListOf<String>(); val reactions = mutableListOf<Reaction>()
        val speaker = object : com.rishitgoklani.hermes_front_mobile.domain.SpeechSynthesizer { override fun enqueue(text: String) { said += text }; override suspend fun awaitDone() {}; override fun stop() {} }
        init { HermesTaskAnnouncer(scope, events, liveOpen, { front }, { ctx }, poster, speaker, { reactions += it }).start() }
    }

    @Test fun anOutcomeWithNoConversationIsNotifiedReactedToAndSpoken() = runTest {
        val r = Rig(backgroundScope); runCurrent(); r.events.emit(TaskEvent.Finished("a", "Ordered it.")); runCurrent()
        assertEquals("Hermes finished", r.poster.posted.single().first); assertEquals(listOf("Ordered it."), r.said); assertEquals(listOf(Reaction.Nod), r.reactions)
        assertTrue(r.events.pending().isEmpty())
    }
    @Test fun anOpenConversationHandlesItItself() = runTest { val r = Rig(backgroundScope, live = true); runCurrent(); r.events.emit(TaskEvent.Finished("a", "x")); runCurrent(); assertTrue(r.poster.posted.isEmpty() && r.said.isEmpty()) }
    @Test fun newsTheConversationNeverToldIsAnnouncedWhenItCloses() = runTest {
        val r = Rig(backgroundScope, live = true); runCurrent()
        r.events.emit(TaskEvent.Finished("a", "told")); r.events.emit(TaskEvent.Question("b", "Pay 40?")); runCurrent()
        r.events.heard(TaskEvent.Finished("a", "told"))
        r.liveOpen.value = false; runCurrent()
        assertEquals(listOf("Hermes needs you" to "Pay 40?"), r.poster.posted.map { it.first to it.second })
        r.liveOpen.value = true; runCurrent(); r.liveOpen.value = false; runCurrent()
        assertEquals("announced once", 1, r.poster.posted.size)
    }
    @Test fun newsWaitingWhenTheAppStartsIsAnnounced() = runTest {
        val news = com.rishitgoklani.hermes_front_mobile.testing.FakeTaskNews(); news.untold += TaskEvent.Failed("a", "lost in a restart")
        val poster = FakeNotificationPoster()
        val speaker = object : com.rishitgoklani.hermes_front_mobile.domain.SpeechSynthesizer { override fun enqueue(text: String) {}; override suspend fun awaitDone() {}; override fun stop() {} }
        HermesTaskAnnouncer(backgroundScope, news, kotlinx.coroutines.flow.MutableStateFlow(false), { false }, { QuietContext() }, poster, speaker, {}).start(); runCurrent()
        assertEquals("lost in a restart", poster.posted.single().second)
    }
    @Test fun quietTimesAndTheBackgroundOnlyNotify() = runTest {
        val a = Rig(backgroundScope, ctx = QuietContext(dnd = true)); val b = Rig(backgroundScope, front = false); runCurrent()
        a.events.emit(TaskEvent.Failed("a", "boom")); b.events.emit(TaskEvent.Failed("a", "boom")); runCurrent()
        assertEquals(1, a.poster.posted.size); assertTrue(a.said.isEmpty()); assertEquals(1, b.poster.posted.size); assertTrue(b.said.isEmpty())
    }
    @Test fun progressNeverAnnounces() = runTest { val r = Rig(backgroundScope); runCurrent(); r.events.emit(TaskEvent.Progress("a", "x")); runCurrent(); assertTrue(r.poster.posted.isEmpty()) }

    private fun waiting() = flow<String> { CompletableDeferred<Unit>().await() }

    @Test fun askingAgainForTheSameJobDoesNotStartASecondOne() = runTest {
        var n = 0; val gw = FakeHermesTaskGateway { _, _ -> waiting() }
        val d = DelegateToHermes(gw, backgroundScope, newId = { "t${++n}" })
        HermesTaskTool.handle(d, args("task" to "Order running shoes.")); runCurrent()
        val again = HermesTaskTool.handle(d, args("task" to "order   running shoes")); runCurrent()
        assertEquals(HermesTaskTool.ALREADY, again.message); assertEquals("t1", again.data!!["task_id"]!!.jsonPrimitive.content)
        assertEquals(1, gw.calls.size); assertEquals(1, d.tasks.value.size)
        assertEquals(HermesTaskTool.STARTED, HermesTaskTool.handle(d, args("task" to "book a cab")).message)
    }

    @Test fun cancellingWithSeveralOpenTasksNeedsTheIdAndStatusListsThemAll() = runTest {
        var n = 0
        val d = DelegateToHermes(FakeHermesTaskGateway { _, _ -> waiting() }, backgroundScope, newId = { "t${++n}" })
        d.start("order shoes"); d.start("research cameras"); runCurrent()
        val status = HermesTaskTool.handle(d, args("mode" to "status")).message
        assertTrue(status, "t1" in status && "t2" in status && "order shoes" in status)
        val refused = HermesTaskTool.handle(d, args("mode" to "cancel"))
        assertEquals(ActionResult.FAILED, refused.status); assertTrue(d.tasks.value.all { it.active })
        assertEquals(ActionResult.COMPLETED, HermesTaskTool.handle(d, args("mode" to "cancel", "task_id" to "t1")).status)
        assertEquals(ActionResult.COMPLETED, HermesTaskTool.handle(d, args("mode" to "cancel")).status)
        assertEquals(ActionResult.FAILED, HermesTaskTool.handle(d, args("mode" to "cancel")).status)
    }
}
