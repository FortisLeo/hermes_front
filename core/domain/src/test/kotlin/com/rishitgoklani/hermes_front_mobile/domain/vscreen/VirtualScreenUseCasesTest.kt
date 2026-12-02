package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualScreenUseCasesTest {
    private val f = VScreenFixture()

    @Test fun openingCreatesTheScreenStartsTheAppAndShowsWhatIsThere() = runTest {
        val r = f.open("Settings", "check the wifi")
        assertEquals(ActionResult.COMPLETED, r.status)
        assertTrue(r.message.startsWith("Opened Settings on the virtual screen.\nobservation_id obs-"))
        assertTrue("Wi-Fi" in r.message)
        assertEquals(1, f.phone.created); assertEquals(VPhase.Agent, f.session.state.value.phase); assertEquals("check the wifi", f.session.state.value.goal)
    }

    @Test fun aSecondAppGoesOnTheSameScreen() = runTest {
        f.opened(); f.opened("Calculator")
        assertEquals(1, f.phone.created); assertEquals("Calculator", f.session.state.value.app)
    }

    @Test fun anUnknownAppCreatesNothing() = runTest {
        assertEquals(ActionResult.FAILED, f.open("Nope").status)
        assertEquals(0, f.phone.created)
    }

    @Test fun aScreenMadeForAnAppThatFailsToOpenIsDestroyed() = runTest {
        f.phone.onLaunch = { _ -> "refused" }
        assertEquals(ActionResult.FAILED, f.opened().status)
        assertEquals(1, f.phone.destroyed); assertEquals(VPhase.Closed, f.session.state.value.phase)
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun aPhoneThatCannotMakeAScreenSaysSoAndOpensNothingAnywhere() = runTest {
        f.phone.createFails = "I could not start the virtual screen with root."
        assertEquals("I could not start the virtual screen with root.", f.opened().message)
        assertTrue(f.phone.launched.isEmpty())
    }

    @Test fun tappingByTextTapsItsCentreAndHandsOutTheNextObservation() = runTest {
        val first = f.opened()
        val r = f.act(first.observationId, "action" to "tap", "text" to "Wi-Fi")
        assertEquals(ActionResult.COMPLETED, r.status); assertEquals(listOf("tap 360,650"), f.phone.inputs)
        assertTrue(r.message.startsWith("Tapped \"Wi-Fi\"."))
        assertNotEquals(first.observationId, r.observationId)
    }

    @Test fun swipeTypeKeyAndLongPress() = runTest {
        var id = f.opened().observationId
        for (a in listOf(arrayOf("action" to "swipe", "direction" to "up"), arrayOf("action" to "type", "value" to "wifi"), arrayOf("action" to "key", "key" to "back"), arrayOf("action" to "long_press", "x" to 5, "y" to 5))) {
            val r = f.act.invoke(args("observation_id" to id, *a.map { it.first to it.second as Any }.toTypedArray()))
            assertEquals(r.message, ActionResult.COMPLETED, r.status); id = r.observationId
        }
        assertEquals(listOf("swipe 360,960 360,320", "type wifi", "key Back", "tap 5,5 long"), f.phone.inputs)
    }

    @Test fun anOldObservationIdIsRejected() = runTest {
        val first = f.opened()
        f.observe()
        val r = f.act(first.observationId, "action" to "tap", "text" to "Wi-Fi")
        assertEquals(ActionResult.FAILED, r.status); assertEquals(VirtualScreenSession.STALE, r.message)
        assertEquals(VirtualScreenSession.STALE, f.act("", "action" to "tap", "text" to "Wi-Fi").message)
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun anActionIsRejectedWhenAnotherAppAppearedSinceTheLook() = runTest {
        val id = f.opened().observationId
        f.phone.screen = UiNode(pkg = "com.other", right = 720, bottom = 1280)
        assertEquals(VirtualScreenSession.STALE, f.act(id, "action" to "key", "key" to "enter").message)
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun aPointIsRejectedWhenWhatIsUnderItChanged() = runTest {
        val id = f.opened().observationId
        f.phone.screen = settingsScreen().let { it.copy(children = it.children.map { n -> if (n.text == "Wi-Fi") n.copy(text = "Delete account") else n }) }
        assertEquals(VirtualScreenSession.STALE, f.act(id, "action" to "tap", "x" to 100, "y" to 650).message)
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun badArgumentsDoNothing() = runTest {
        val id = f.opened().observationId
        for (a in listOf(arrayOf<Pair<String, Any>>("action" to "tap"), arrayOf("action" to "tap", "x" to 9000, "y" to 1), arrayOf("action" to "type"), arrayOf("action" to "key", "key" to "home"), arrayOf("action" to "pinch"), arrayOf("action" to "tap", "text" to "Nowhere")))
            assertEquals(ActionResult.FAILED, f.act.invoke(args("observation_id" to id, *a)).status)
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun everythingNeedsAnOpenScreen() = runTest {
        assertEquals(VirtualScreenSession.NOT_OPEN, f.observe().message)
        assertEquals(VirtualScreenSession.NOT_OPEN, f.act("obs-1", "action" to "tap", "text" to "x").message)
        assertEquals("No virtual screen is open.", f.close().message)
        assertEquals("No virtual screen is open.", f.status().message)
    }

    @Test fun aDeadHostIsNoticed() = runTest {
        f.opened(); f.phone.die()
        assertEquals("false", f.status().data!!["open"]!!.jsonPrimitive.content)
        assertNull(f.session.observation())
    }

    @Test fun observeCanCarryAPicture() = runTest {
        f.opened()
        assertEquals("AQID", f.observe(screenshot = true).data!!["image_base64"]!!.jsonPrimitive.content)
        assertNull(f.observe().data!!["image_base64"])
        f.phone.picture = null
        assertEquals(ActionResult.FAILED, f.observe(screenshot = true).status)
    }

    @Test fun aPageStillSlidingInIsReadAgainUntilItHoldsStill() = runTest {
        var reads = 0
        val session = VirtualScreenSession(f.phone, f.phone, { _ -> reads++; settingsScreen().copy(left = maxOf(0, 3 - reads) * 100) })
        val seen = session.look(f.phone.create())
        assertEquals(0, seen.tree!!.left); assertEquals(4, reads)
        var moving = 0
        val spinner = VirtualScreenSession(f.phone, f.phone, { _ -> settingsScreen().copy(left = moving++) })
        spinner.look(f.phone.display()!!); assertEquals(7, moving)
    }

    @Test fun anUnreadableScreenIsSaidPlainly() = runTest {
        f.phone.screen = null
        assertTrue("could not be read" in f.opened().message)
    }

    @Test fun closeDestroysTheScreen() = runTest {
        f.opened()
        assertEquals(ActionResult.COMPLETED, f.close().status)
        assertEquals(1, f.phone.destroyed); assertEquals(VScreenState(), f.session.state.value)
    }

    @Test fun aGateRefusesEveryAgentOperation() = runTest {
        var reason: String? = null
        val g = VScreenFixture(listOf(AgentGate { reason }))
        val id = g.opened().observationId
        reason = "Not now."
        listOf(g.opened(), g.observe(), g.act(id, "action" to "tap", "text" to "Wi-Fi")).forEach { assertEquals(ActionResult.DENIED, it.status); assertEquals("Not now.", it.message) }
        assertTrue(g.phone.inputs.isEmpty())
        assertEquals(ActionResult.COMPLETED, g.close().status)   // giving the screen back is always allowed
        assertEquals(1, g.phone.destroyed)
    }

    @Test fun toolsPassTheirArgumentsAndAreAudited() = runTest {
        val opened = f.tools.getValue("vscreen_open").executor.execute(args("app" to "Settings"))
        f.tools.getValue("vscreen_act").executor.execute(args("action" to "tap", "text" to "Wi-Fi", "observation_id" to opened.observationId))
        f.tools.getValue("vscreen_observe").executor.execute(args())
        f.tools.getValue("vscreen_status").executor.execute(args())
        f.tools.getValue("vscreen_close").executor.execute(args())
        assertEquals(listOf("vscreen_open", "vscreen_act", "vscreen_observe", "vscreen_status", "vscreen_close"), f.audit.entries.map { it.first })
        assertEquals(listOf("tap 360,650"), f.phone.inputs)
    }
}
