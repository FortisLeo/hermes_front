package com.rishitgoklani.hermes_front_mobile.domain.hermes

import com.rishitgoklani.hermes_front_mobile.testing.FakeHermesTaskGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HermesTasksTest {
    private fun args(vararg p: Pair<String, String>) = JsonObject(p.associate { it.first to JsonPrimitive(it.second) })
    private var n = 0
    private fun delegate(scope: kotlinx.coroutines.CoroutineScope, gw: FakeHermesTaskGateway, timeout: Long = 60_000, max: Int = 3) = DelegateToHermes(gw, scope, { 0L }, timeout, max, { "t${++n}" })

    @Test fun aTaskRunsInItsOwnSessionAndFinishesWithASpeakableSummary() = runTest {
        val gw = FakeHermesTaskGateway { _, _ -> flow { emit("**Ordered** the "); emit("headphones. Total is 40 dollars.") } }
        val d = delegate(backgroundScope, gw); val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        val id = d.start("order headphones").getOrThrow(); runCurrent()
        assertEquals("deskbot-task-$id", gw.calls.single().first)
        assertTrue("never pay" in gw.calls.single().second.lowercase() || "never tap pay" in gw.calls.single().second.lowercase())
        assertEquals(TaskStatus.Done, d.get(id)!!.status)
        assertEquals(TaskEvent.Finished(id, "Ordered the headphones. Total is 40 dollars."), events.single())
    }

    @Test fun aNeedUserLineBecomesAQuestionAndTheAnswerContinuesTheSameSession() = runTest {
        var turn = 0
        val gw = FakeHermesTaskGateway { _, _ -> flow { emit(if (turn++ == 0) "At checkout.\nNEED_USER: Shall I place the order for 40 dollars?" else "Placed.") } }
        val d = delegate(backgroundScope, gw); val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        val id = d.start("buy it").getOrThrow(); runCurrent()
        assertEquals(TaskStatus.NeedsUser, d.get(id)!!.status)
        assertEquals(TaskEvent.Question(id, "Shall I place the order for 40 dollars?"), events.single())
        assertTrue(d.reply(id, "yes go ahead").isSuccess); runCurrent()
        assertEquals(2, gw.calls.size); assertEquals(gw.calls[0].first, gw.calls[1].first)
        assertTrue("yes go ahead" in gw.calls[1].second)
        assertEquals(TaskStatus.Done, d.get(id)!!.status)
    }

    @Test fun repliesAreRefusedWhenHermesAskedNothing() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { awaitCancellationForever() } })
        val id = d.start("x").getOrThrow(); runCurrent()
        assertTrue(d.reply(id, "yes").isFailure); assertTrue(d.reply("nope", "yes").isFailure)
    }

    private suspend fun awaitCancellationForever() { CompletableDeferred<Unit>().await() }

    @Test fun hermesCallsOnThePhoneBecomeProgressNotesAndTheLatestStep() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { awaitCancellationForever() } })
        val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        val id = d.start("find shoes").getOrThrow(); runCurrent()
        d.noteCall("deskbot_app_open", args("name" to "Chrome")); d.noteCall("deskbot_app_open", args("name" to "Chrome")); d.noteCall("ui_click", args("text" to "Search")); d.noteCall("battery", args()); runCurrent()
        assertEquals(listOf("Hermes opened Chrome.", "Hermes tapped 'Search'."), events.map { (it as TaskEvent.Progress).text })
        assertEquals("tapped 'Search'", d.get(id)!!.step); assertEquals("Hermes: tapped 'Search'", d.get(id)!!.label())
    }

    @Test fun progressWithNoRunningTaskIsIgnored() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway()); val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        d.noteCall("app_open", args("name" to "Chrome")); runCurrent(); assertTrue(events.isEmpty())
    }

    @Test fun cancelStopsTheTaskAndSaysNothing() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { awaitCancellationForever() } }); val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        val id = d.start("x").getOrThrow(); runCurrent(); assertTrue(d.busy)
        assertTrue(d.cancel(id)); runCurrent()
        assertEquals(TaskStatus.Cancelled, d.get(id)!!.status); assertFalse(d.busy); assertTrue(events.isEmpty()); assertFalse(d.cancel(id))
    }

    @Test fun aTaskThatRunsTooLongFailsWithAClearReason() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { awaitCancellationForever() } }, timeout = 120_000); val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        val id = d.start("x").getOrThrow(); advanceTimeBy(121_000); runCurrent()
        assertEquals(TaskStatus.Failed, d.get(id)!!.status); assertEquals(TaskEvent.Failed(id, "it took longer than 2 minutes"), events.single())
    }

    @Test fun aGatewayErrorFailsTheTask() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { throw java.io.IOException("Hermes HTTP 401") } }); val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        val id = d.start("x").getOrThrow(); runCurrent(); assertEquals(TaskEvent.Failed(id, "Hermes HTTP 401"), events.single())
    }

    @Test fun emptyGoalsAndTooManyTasksAreRefused() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { awaitCancellationForever() } }, max = 2)
        assertTrue(d.start("  ").isFailure); d.start("a").getOrThrow(); d.start("b").getOrThrow(); runCurrent()
        assertTrue(d.start("c").exceptionOrNull()!!.message!!.contains("2 tasks"))
    }

    @Test fun describeReadsTheLatestOrAnIdentifiedTask() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway()); assertEquals("No Hermes tasks yet.", d.describe(null))
        val id = d.start("x").getOrThrow(); runCurrent(); assertEquals("Task $id finished: Done.", d.describe(id)); assertNull(d.get("zzz"))
    }

    @Test fun speakableStripsMarkdownAndShortens() {
        assertEquals("Hello world", HermesReply.speakable("# **Hello**   `world`"))
        assertTrue(HermesReply.speakable("word ".repeat(400)).length <= 502)
    }

    @Test fun stepNarratorNamesTheThingTouched() {
        assertEquals("opened Chrome", StepNarrator.say("app_open", args("package" to "Chrome")))
        assertEquals("read the screen", StepNarrator.say("deskbot_ui_tree", args()))
        assertNull(StepNarrator.say("battery", args())); assertEquals("used wake on lan", StepNarrator.say("wake_on_lan", args()))
    }
}

class DelegateCancelAllTest {
    @org.junit.Test fun cancelAllStopsEveryActiveTask() = kotlinx.coroutines.test.runTest {
        val delegate = DelegateToHermes({ _, _ -> kotlinx.coroutines.flow.flow { kotlinx.coroutines.awaitCancellation() } }, backgroundScope)
        delegate.start("one"); delegate.start("two")
        delegate.cancelAll()
        org.junit.Assert.assertEquals(listOf(TaskStatus.Cancelled, TaskStatus.Cancelled), delegate.tasks.value.map { it.status })
    }
}
