package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.eval.CallSource
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTest {
    private val f = VScreenFixture()
    private val plan = listOf("Open Wi-Fi", "Find the network", "Check the signal")
    private suspend fun <T> from(source: String, block: suspend () -> T): T = withContext(CallSource(source)) { block() }

    @Test fun hermesWorkingInTheBackgroundHasItsPlanAndStepsSpoken() = runTest {
        from(CallSource.BRIDGE) {
            val opened = f.open("Settings", "check wifi", plan)
            assertTrue("Progress: Here is my plan: Open Wi-Fi, then Find the network, then Check the signal." in opened.message)
            f.now += 10_000
            f.act(opened.observationId, "action" to "tap", "text" to "Wi-Fi", "step_done" to 1, "note" to "Wi-Fi is open")
        }
        assertEquals(listOf("Here is my plan: Open Wi-Fi, then Find the network, then Check the signal.", "Step 1 of 3 done: Wi-Fi is open. Next, Find the network."), f.spoken)
        assertEquals("Step 2 of 3: Wi-Fi is open", f.session.state.value.progress.brief())
        assertEquals("Step 2 of 3: Wi-Fi is open", PreviewUi.of(f.session.state.value)!!.status)
    }

    @Test fun updatesAreNotSpokenOnTopOfEachOtherButTheLastStepAlwaysIs() = runTest {
        from(CallSource.BRIDGE) {
            f.progress.let { f.open("Settings", "", plan) }
            f.progress.acted(1, ""); f.progress.acted(2, ""); assertEquals(1, f.spoken.size)
            f.progress.acted(3, "Signal is strong")
        }
        assertEquals("Step 3 of 3 done: Signal is strong.", f.spoken.last()); assertEquals(2, f.spoken.size)
        assertEquals("All 3 steps done: Signal is strong", f.session.state.value.progress.brief())
    }

    @Test fun inALiveConversationTheModelIsAskedToSayItAndTheAppStaysQuiet() = runTest {
        val r = from(CallSource.LIVE) { f.open("Settings", "", plan) }
        assertTrue("Say to the user in one short line: Here is my plan" in r.message)
        assertTrue(f.spoken.isEmpty())
    }

    @Test fun aQuietModelIsReminded() = runTest {
        f.open("Settings")
        repeat(4) { assertNull(f.progress.acted(null, "")) }
        assertTrue(f.progress.acted(null, "")!!.contains("one line update"))
    }

    @Test fun plansStayShortAndSpeakable() = runTest {
        assertEquals(8, TaskProgress.steps(List(20) { " step\n$it " }).size)
        assertEquals("step 0", TaskProgress.steps(listOf(" step\n0 ", "  ")).single())
        f.open("Settings", "", plan)
        f.progress.acted(99, "x".repeat(500))
        assertEquals(3, f.session.state.value.progress.done); assertEquals(TaskProgress.MAX_NOTE_CHARS, f.session.state.value.progress.note.length)
    }

    @Test fun thePlanArrivesAsAListOrAsTheStringALiveModelSends() {
        assertEquals(listOf("a", "b"), buildJsonObject { put("plan", buildJsonArray { add(JsonPrimitive("a")); add(JsonPrimitive("b")) }) }.strings("plan"))
        assertEquals(listOf("a", "b"), args("plan" to """["a","b"]""").strings("plan"))
        assertEquals(listOf("a", "b"), args("plan" to "a\nb").strings("plan"))
        assertEquals(emptyList<String>(), args().strings("plan"))
    }

    @Test fun closingForgetsThePlan() = runTest { f.open("Settings", "", plan); f.close(); assertNull(f.session.state.value.progress.brief()) }
}
