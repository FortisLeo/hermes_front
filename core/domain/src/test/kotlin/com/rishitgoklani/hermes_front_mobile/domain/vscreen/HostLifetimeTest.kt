package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.testing.FakeAppResolver
import com.rishitgoklani.hermes_front_mobile.testing.FakeVirtualScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the host must survive, and what the agent hears when it does not. Uses the real client over a slow in-memory pipe. */
@OptIn(ExperimentalCoroutinesApi::class)
class HostLifetimeTest {
    private val host = FakeVirtualScreen(settingsScreen())
    private var closed = 0
    private var replyAfterMs = 100L
    /** Operations after which the host is dead. */
    private var diesOn: String? = null
    private var dead = false
    private val remote = RemoteVirtualScreen(launcher = {
        val dispatcher = HostDispatcher(host)
        object : HostLink {
            override suspend fun exchange(line: String, timeoutMs: Long): String = withTimeout(timeoutMs) {
                if (diesOn != null && "\"op\":\"$diesOn\"" in line) dead = true
                if (dead) error("pipe closed")
                delay(replyAfterMs)
                dispatcher.handle(line)
            }
            override fun close() { closed++ }
        }
    })
    private val safety = VScreenSafety(VScreenAppPolicy("com.deskbot"))
    private val session = VirtualScreenSession(remote, remote, remote)
    private val progress = ProgressReporter(session, {})
    private val open = OpenVirtualScreen(session, FakeAppResolver(), LaunchOnVirtualScreen(remote), safety, progress)

    private class Sink : PreviewSink {
        var shown: PreviewUi? = null; var frames = 0
        override fun show(ui: PreviewUi, display: VDisplay) { shown = ui }
        override fun frame(jpeg: ByteArray) { frames++ }
        override fun hide() { shown = null }
    }

    @Test fun aCallerCancelledInTheMiddleOfARequestDoesNotCostTheScreen() = runTest {
        remote.create()
        val refresh = async { remote.screenshot() }
        advanceTimeBy(50); refresh.cancel(); runCurrent(); advanceTimeBy(200)
        assertTrue(refresh.isCancelled); assertNotNull(remote.display()); assertEquals(0, closed)
        assertTrue(remote.tap(1, 1))   // and the pipe is still in step
    }

    @Test fun thePreviewFeedAndProgressUpdatesLeaveAScreenOpeningWithAPlanAlive() = runTest {
        val sink = Sink()
        val feed = launch { PreviewFeed(session, sink).run() }
        val r = open("Settings", "check wifi", listOf("Open Wi-Fi", "Go back"))
        assertEquals(r.message, ActionResult.COMPLETED, r.status)
        repeat(20) { progress.acted(null, "note $it"); advanceTimeBy(130) }   // updates while pictures are in flight
        assertNotNull(remote.display()); assertEquals(0, closed); assertTrue(sink.frames > 0); assertEquals("Step 1 of 2: note 19", sink.shown!!.status)
        session.shutdown(); advanceTimeBy(1_000); runCurrent()
        assertNull(sink.shown); feed.cancel()
    }

    @Test fun aRequestThatTimesOutDropsTheHostWithASpeakableError() = runTest {
        remote.create(); replyAfterMs = 60_000
        val e = runCatching { remote.tap(1, 1) }.exceptionOrNull()
        assertTrue("$e", e is VScreenException && e.message == RemoteVirtualScreen.STOPPED)
        assertTrue(e !is CancellationException); assertNull(remote.display()); assertEquals(1, closed)
    }

    @Test fun openNeverReportsSuccessForAScreenWhoseHostDiedWhileItWasBeingRead() = runTest {
        diesOn = "tree"
        val r = open("Settings")
        assertEquals(ActionResult.FAILED, r.status); assertEquals(RemoteVirtualScreen.STOPPED, r.message)
        assertEquals(VPhase.Closed, session.state.value.phase)
    }

    @Test fun anUnreadableScreenOnADeadHostIsFoundByAskingIt() = runTest {
        // The tree comes from elsewhere (the accessibility service) and is simply empty; the host died without any request noticing.
        val blind = VirtualScreenSession(remote, remote, { null })
        diesOn = "ping"
        val r = OpenVirtualScreen(blind, FakeAppResolver(), LaunchOnVirtualScreen(remote), safety, ProgressReporter(blind, {}))("Settings")
        assertEquals(ActionResult.FAILED, r.status); assertEquals(RemoteVirtualScreen.STOPPED, r.message)
    }

    @Test fun actAndObserveSayWhenTheHostDied() = runTest {
        val id = open("Settings").observationId
        diesOn = "tap"
        val acted = ActOnVirtualScreen(session, safety, progress).invoke(args("action" to "tap", "text" to "Wi-Fi", "observation_id" to id))
        assertEquals(RemoteVirtualScreen.STOPPED, acted.message)
        assertEquals(VirtualScreenSession.NOT_OPEN, ObserveVirtualScreen(session, safety)().message)
    }

    @Test fun aStopPressedWhileOpeningIsReportedAsAStop() = runTest {
        val opening = async { open("Settings") }
        while (session.state.value.phase == VPhase.Closed) advanceTimeBy(20)
        session.stopByUser()
        val r = opening.await()
        assertEquals(ActionResult.DENIED, r.status); assertEquals(VirtualScreenSession.USER_STOPPED, r.message)
    }
}
