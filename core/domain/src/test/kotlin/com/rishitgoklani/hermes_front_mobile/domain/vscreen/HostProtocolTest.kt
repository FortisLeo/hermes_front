package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.testing.FakeVirtualScreen
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app side and the host side of the wire, joined in memory. */
class HostProtocolTest {
    private val host = FakeVirtualScreen(UiNode(pkg = "com.android.settings", right = 720, bottom = 1280, children = listOf(
        UiNode(text = "Wi-Fi", left = 10, top = 20, right = 300, bottom = 90, clickable = true),
        UiNode(desc = "PIN", editable = true, password = true, focused = true, enabled = false, checked = false),
    )))
    private val dispatcher = HostDispatcher(host)
    private var closed = 0
    private var broken = false
    private var launches = 0
    private val screen = RemoteVirtualScreen {
        launches++
        object : HostLink {
            override suspend fun exchange(line: String, timeoutMs: Long) = if (broken) error("pipe closed") else dispatcher.handle(line)
            override fun close() { closed++ }
        }
    }

    private suspend fun refusal(block: suspend () -> Unit): String = try { block(); "" } catch (e: VScreenException) { e.message!! }

    @Test fun createsUsesAndDestroysTheDisplay() = runTest {
        val d = screen.create()
        assertEquals(720, d.width); assertEquals(d, screen.display())
        assertTrue(screen.tap(10, 20)); assertTrue(screen.swipe(1, 1, 5, 5)); assertTrue(screen.key(VKey.Back)); assertTrue(screen.typeText("café"))
        assertEquals(listOf("tap 10,20", "swipe 1,1 5,5", "key Back", "type café"), host.inputs)
        assertArrayEquals(byteArrayOf(1, 2, 3), screen.screenshot())
        assertNull(screen.launch("com.android.settings/.MainSettings"))
        assertEquals(listOf(VTask(100, d.id, "com.android.settings", true)), screen.tasks())
        assertTrue(screen.moveTask(100, 0)); assertTrue(screen.removeTask(100))
        screen.destroy()
        assertNull(screen.display()); assertEquals(1, host.destroyed); assertEquals(1, closed)
    }

    @Test fun theElementTreeSurvivesTheWire() = runTest {
        assertEquals(host.screen, screen.tree(screen.create()))
        assertNull(screen.tree(VDisplay(99, 1, 1)))
    }

    @Test fun createTwiceKeepsOneDisplayAndOneHost() = runTest { assertEquals(screen.create(), screen.create()); assertEquals(1, launches) }

    @Test fun nothingWorksWithoutADisplayAndNothingStartsAHost() = runTest {
        assertEquals(RemoteVirtualScreen.CLOSED, refusal { screen.tap(1, 1) })
        assertEquals(0, launches); assertTrue(host.inputs.isEmpty())
    }

    @Test fun aDeadHostDropsTheDisplay() = runTest {
        screen.create(); broken = true
        assertEquals(RemoteVirtualScreen.STOPPED, refusal { screen.tap(1, 1) })
        assertNull(screen.display()); assertEquals(1, closed)
    }

    @Test fun aFailedCreateLeavesNothingBehind() = runTest {
        host.createFails = "no"
        assertTrue(refusal { screen.create() }.contains("would not create"))
        assertNull(screen.display()); assertEquals(1, closed)
    }

    @Test fun theHostRefusesPointsOutsideTheDisplayUnknownKeysAndStrangeComponents() = runTest {
        screen.create()
        assertTrue(refusal { screen.tap(720, 5) }.contains("outside"))
        assertTrue(refusal { screen.swipe(5, 5, -1, 5) }.contains("outside"))
        assertTrue(refusal { screen.launch("a.b/.C; reboot") }.contains("component"))
        assertTrue(refusal { screen.typeText("x".repeat(HostDispatcher.MAX_TEXT + 1)) }.contains("too long"))
        assertTrue(host.inputs.isEmpty() && host.launched.isEmpty())
        assertTrue(screen.display() != null)   // a refusal keeps the display
    }

    @Test fun theHostRefusesInputWithoutADisplayAndKeysThatActOnTheWholePhone() = runTest {
        assertFalse(HostProtocol.parse(dispatcher.handle(HostProtocol.request(1, "tap") { put("x", 1); put("y", 1) }))!!.flag("ok"))
        host.create(VDisplaySpec())
        val home = HostProtocol.parse(dispatcher.handle(HostProtocol.request(2, "key") { put("key", "Home") }))!!
        assertEquals("key not allowed", home.text("error"))
        assertFalse(HostProtocol.parse(dispatcher.handle("not json"))!!.flag("ok"))
    }

    @Test fun treeLadderUsesTheFirstSourceThatAnswers() = runTest {
        val node = UiNode(text = "second")
        val ladder = VirtualTreeLadder(listOf(VirtualTreeSource { null }, VirtualTreeSource { error("off") }, VirtualTreeSource { node }, VirtualTreeSource { UiNode(text = "third") }))
        assertEquals(node, ladder.tree(VDisplay(3, 1, 1)))
        assertNull(VirtualTreeLadder(emptyList()).tree(VDisplay(3, 1, 1)))
    }

    @Test(expected = IllegalArgumentException::class) fun aVirtualDisplayIsNeverTheMainScreen() { VDisplay(0, 1, 1) }
}
