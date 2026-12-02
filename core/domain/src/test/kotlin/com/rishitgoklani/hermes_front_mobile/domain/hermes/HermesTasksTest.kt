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
        assertEquals(DelegateToHermes.NOT_ANSWERED, d.reply(id, "yes go ahead").exceptionOrNull()!!.message)
        assertEquals("the app refuses an answer nobody gave", 1, gw.calls.size)
        d.userSpoke()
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

    @Test fun whatTheUserSaidBeforeTheQuestionDoesNotAnswerIt() = runTest {
        val gate = CompletableDeferred<Unit>()
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { gate.await(); emit("NEED_USER: Pay 40?") } })
        val id = d.start("x").getOrThrow(); runCurrent(); d.userSpoke(); gate.complete(Unit); runCurrent()
        assertTrue(d.reply(id, "yes").isFailure)
    }

    @Test fun aQuestionNobodyAnswersIsGivenUpAndFreesItsSlot() = runTest {
        val d = DelegateToHermes(FakeHermesTaskGateway { _, _ -> flow { emit("NEED_USER: Which size?") } }, backgroundScope, newId = { "t${++n}" }, maxActive = 1, answerTimeoutMs = 600_000)
        val id = d.start("shoes").getOrThrow(); runCurrent(); assertTrue(d.start("other").isFailure)
        advanceTimeBy(601_000); runCurrent()
        assertEquals(TaskStatus.Failed, d.get(id)!!.status); assertTrue((d.pending().single() as TaskEvent.Failed).reason.contains("nobody answered"))
        assertTrue(d.start("other").isSuccess)
    }

    @Test fun anAnsweredQuestionDoesNotExpireTheContinuedRun() = runTest {
        var turn = 0
        val d = DelegateToHermes(FakeHermesTaskGateway { _, _ -> if (turn++ == 0) flow { emit("NEED_USER: Size?") } else flow { awaitCancellationForever() } }, backgroundScope, timeoutMs = 3_600_000, answerTimeoutMs = 600_000)
        val id = d.start("shoes").getOrThrow(); runCurrent(); d.userSpoke(); d.reply(id, "nine").getOrThrow(); advanceTimeBy(700_000); runCurrent()
        assertEquals(TaskStatus.Running, d.get(id)!!.status)
    }

    @Test fun anEmptyReplyIsNotReportedAsSuccess() = runTest {
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { } }); val id = d.start("x").getOrThrow(); runCurrent()
        assertEquals(TaskStatus.Failed, d.get(id)!!.status)
    }

    @Test fun aResultThatArrivesAfterCancelIsDropped() = runTest {
        val gate = CompletableDeferred<Unit>()
        val d = delegate(backgroundScope, FakeHermesTaskGateway { _, _ -> flow { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }; emit("Ordered.") } })
        val events = mutableListOf<TaskEvent>(); backgroundScope.launch { d.events.toList(events) }; runCurrent()
        val id = d.start("x").getOrThrow(); runCurrent(); d.cancel(id); gate.complete(Unit); runCurrent()
        assertEquals(TaskStatus.Cancelled, d.get(id)!!.status); assertTrue(events.isEmpty()); assertTrue(d.pending().isEmpty())
    }

    @Test fun aTaskLeftOpenByAKilledAppIsReportedLost() = runTest {
        val journal = object : TaskJournal { var saved = emptyList<OpenTask>(); override fun save(open: List<OpenTask>) { saved = open }; override fun load() = saved }
        val first = DelegateToHermes(FakeHermesTaskGateway { _, _ -> flow { awaitCancellationForever() } }, backgroundScope, newId = { "k1" }, journal = journal)
        first.start("order mugs"); runCurrent(); assertEquals(listOf("k1"), journal.saved.map { it.id })
        val reborn = DelegateToHermes(FakeHermesTaskGateway(), backgroundScope, journal = journal); reborn.recover()
        assertEquals(TaskStatus.Failed, reborn.get("k1")!!.status); assertEquals(TaskEvent.Failed("k1", DelegateToHermes.LOST), reborn.pending().single())
        assertTrue(journal.saved.isEmpty())
    }

    @Test fun finishedTasksLeaveTheJournal() = runTest {
        val journal = object : TaskJournal { var saved = emptyList<OpenTask>(); override fun save(open: List<OpenTask>) { saved = open }; override fun load() = saved }
        DelegateToHermes(FakeHermesTaskGateway(), backgroundScope, journal = journal).start("x"); runCurrent(); assertTrue(journal.saved.isEmpty())
    }

    @Test fun openTasksAreNeverPushedOutByFinishedOnes() = runTest {
        var i = 0
        val d = DelegateToHermes(FakeHermesTaskGateway { s, _ -> if (s.endsWith("-t1")) flow { awaitCancellationForever() } else flow { emit("Done.") } }, backgroundScope, newId = { "t${++i}" })
        val first = d.start("long one").getOrThrow(); repeat(30) { d.start("quick $it"); runCurrent() }
        assertEquals(TaskStatus.Running, d.get(first)!!.status); assertEquals(21, d.tasks.value.size); assertTrue(d.cancel(first))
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
