package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewTest {
    private val display = VDisplay(5, 720, 1280)

    @Test fun nothingShowsWithoutAScreenAndStopIsAlwaysThere() {
        assertNull(PreviewUi.of(VScreenState()))
        val agent = PreviewUi.of(VScreenState(VPhase.Agent, display, "Settings", "find wifi"))!!
        assertEquals(listOf(PreviewButton.TakeOver, PreviewButton.Stop), agent.buttons); assertFalse(agent.touchable); assertEquals("find wifi", agent.status)
        val user = PreviewUi.of(VScreenState(VPhase.User, display, "Settings"))!!
        assertTrue(PreviewButton.Stop in user.buttons && PreviewButton.HandBack in user.buttons && user.touchable)
    }

    @Test fun aFingerOnThePictureMapsToTheVirtualScreen() {
        assertEquals(360 to 640, PreviewGeometry.toDisplay(90f, 160f, 180, 320, display))
        assertEquals(0 to 0, PreviewGeometry.toDisplay(10f, 0f, 200, 320, display))      // letterboxed by 10 on each side
        assertNull(PreviewGeometry.toDisplay(5f, 10f, 200, 320, display))
        assertEquals(719 to 1279, PreviewGeometry.toDisplay(180f, 320f, 180, 320, display))
        assertNull(PreviewGeometry.toDisplay(1f, 1f, 0, 0, display))
        assertTrue(PreviewGeometry.isTap(10f, 10f, 14f, 12f, 8f)); assertFalse(PreviewGeometry.isTap(10f, 10f, 10f, 60f, 8f))
    }

    @Test fun theViewerStandsInTheWayOfTheAgent() = runTest {
        assertEquals("locked", WatchableGate { "locked" }.refusal()); assertNull(WatchableGate { null }.refusal())
        val f = VScreenFixture(listOf(WatchableGate { "You could not watch." }))
        assertEquals(ActionResult.DENIED, f.opened().status); assertEquals(0, f.phone.created)
    }

    @Test fun mainScreenTapsOnThePreviewWindowAreRefused() = runTest {
        var ran = 0
        var box: IntArray? = intArrayOf(10, 10, 300, 600)
        fun guard(tool: String) = PreviewAreaGuard(tool, ActionExecutor { ran++; ActionResult.completed() }, { box })
        for ((tool, a) in listOf("ui_click" to args("x" to 50, "y" to 500), "ui_swipe" to args("x1" to 900, "y1" to 900, "x2" to 20, "y2" to 20), "ui_drag" to args("x1" to 11, "y1" to 11),
            "shell" to args("cmd" to "input tap 100 580"), "shell" to args("cmd" to "input touchscreen swipe 900 900 100 100 200"), "shell" to args("cmd" to "echo; input motionevent DOWN 100 100")))
            assertEquals("$tool $a", ActionResult.DENIED, guard(tool).execute(a).status)
        assertEquals(0, ran)
        guard("ui_click").execute(args("x" to 500, "y" to 500)); guard("ui_click").execute(args("text" to "OK")); guard("shell").execute(args("cmd" to "input tap 600 900"))
        box = null; guard("ui_click").execute(args("x" to 50, "y" to 500))
        assertEquals(4, ran)
    }
}
