package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TakeoverTest {
    private val f = VScreenFixture()
    private val takeOver = TakeOverVirtualScreen(f.session)
    private val handBack = HandBackVirtualScreen(f.session)
    private val stop = StopVirtualScreen(f.session)
    private val touch = TouchVirtualScreen(f.session)
    private val toPhone = MoveVirtualScreenToPhone(f.session, f.phone)

    @Test fun whileTheUserHoldsTheScreenEveryAgentOperationIsRefusedPlainly() = runTest {
        val id = f.opened().observationId
        assertTrue(takeOver())
        for (r in listOf(f.opened("Calculator"), f.observe(screenshot = true), f.act(id, "action" to "tap", "text" to "Wi-Fi"), f.close())) {
            assertEquals(ActionResult.DENIED, r.status); assertEquals(VirtualScreenSession.USER_HOLDS, r.message); assertEquals(null, r.data)
        }
        assertTrue(f.phone.inputs.isEmpty()); assertEquals(0, f.phone.destroyed)
        assertTrue("taken it over" in f.status().message)
    }

    @Test fun theUsersFingerReachesTheScreenOnlyWhileTheyHoldIt() = runTest {
        f.opened()
        assertFalse(touch.tap(1, 2)); assertFalse(touch.back())
        takeOver()
        assertTrue(touch.tap(1, 2)); assertTrue(touch.swipe(1, 2, 3, 4)); assertTrue(touch.back())
        assertEquals(listOf("tap 1,2", "swipe 1,2 3,4", "key Back"), f.phone.inputs)
    }

    @Test fun afterHandBackTheAgentMustLookAgain() = runTest {
        val before = f.opened().observationId
        takeOver(); assertTrue(handBack()); assertFalse(handBack())
        assertEquals(VirtualScreenSession.STALE, f.act(before, "action" to "tap", "text" to "Wi-Fi").message)
        val now = f.observe().observationId
        assertEquals(ActionResult.COMPLETED, f.act(now, "action" to "tap", "text" to "Wi-Fi").status)
    }

    @Test fun aLookInFlightShowsTheAgentNothingOnceTheUserTookOver() = runTest {
        var hold: CompletableDeferred<Unit>? = null
        val session = VirtualScreenSession(f.phone, f.phone, { d -> hold?.await(); f.phone.tree(d) })
        session.opened(f.phone.create(), "Settings", "")
        hold = CompletableDeferred()
        val observing = async { ObserveVirtualScreen(session, f.safety).invoke(screenshot = true) }
        testScheduler.runCurrent()
        session.takeOver(); hold!!.complete(Unit)
        val result = observing.await()
        assertEquals(ActionResult.DENIED, result.status); assertEquals(null, result.data)
    }

    @Test fun anActionInFlightDoesNotTouchTheScreenOnceTheUserTookOver() = runTest {
        var hold: CompletableDeferred<Unit>? = null
        val session = VirtualScreenSession(f.phone, f.phone, { d -> hold?.await(); f.phone.tree(d) })
        val open = OpenVirtualScreen(session, com.rishitgoklani.hermes_front_mobile.testing.FakeAppResolver(), LaunchOnVirtualScreen(f.phone), f.safety, f.progress)
        val id = open("Settings").observationId
        hold = CompletableDeferred()
        val acting = async { ActOnVirtualScreen(session, f.safety, f.progress).invoke(args("action" to "tap", "text" to "Wi-Fi", "observation_id" to id)) }
        testScheduler.runCurrent()
        session.takeOver(); hold!!.complete(Unit)
        assertEquals(ActionResult.DENIED, acting.await().status)
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun stopClosesTheScreenAndKeepsTheAgentAwayForAMoment() = runTest {
        f.opened(); stop()
        assertEquals(1, f.phone.destroyed); assertEquals(VPhase.Closed, f.session.state.value.phase)
        val again = f.opened()
        assertEquals(VirtualScreenSession.USER_STOPPED, again.message); assertEquals(1, f.phone.created)
        f.now += 31_000
        assertEquals(ActionResult.COMPLETED, f.opened().status)
    }

    @Test fun aScreenNobodyUsesIsClosed() = runTest {
        f.opened()
        f.now += 9 * 60_000; assertFalse(f.session.closeIfIdle())
        takeOver(); f.now += 9 * 60_000; touch.tap(1, 1); f.now += 9 * 60_000
        assertFalse(f.session.closeIfIdle()); assertEquals(0, f.phone.destroyed)
        f.now += 2 * 60_000; assertTrue(f.session.closeIfIdle())
        assertEquals(1, f.phone.destroyed); assertFalse(f.session.closeIfIdle())
    }

    @Test fun theDisplayGoesEvenWhenWhoeverClosedItIsCancelledByThatVeryChange() = runTest {
        f.opened()
        val slow = object : VirtualDisplayPort by f.phone { override suspend fun destroy() { kotlinx.coroutines.delay(10); f.phone.destroy() } }
        val session = VirtualScreenSession(slow, f.phone, f.phone)
        session.opened(f.phone.display()!!, "Settings", "")
        val closer = async { session.shutdown() }
        testScheduler.runCurrent(); closer.cancel(); testScheduler.advanceUntilIdle()
        assertEquals(1, f.phone.destroyed)
    }

    @Test fun stopWorksWhileTheUserHoldsIt() = runTest { f.opened(); takeOver(); stop(); assertEquals(1, f.phone.destroyed) }

    @Test fun aYesToPayDoesNotSurviveAHandover() = runTest {
        val shop = VScreenFixture(screen = UiNode(pkg = "com.shop", right = 720, bottom = 1280, children = listOf(UiNode(text = "Buy now", pkg = "com.shop", right = 720, bottom = 100, clickable = true))))
        val id = shop.opened().observationId
        assertTrue(shop.act(id, "action" to "tap", "text" to "Buy now").message.startsWith("Payment stop"))
        shop.session.takeOver(); shop.session.handBack(); shop.now += 10_000
        val r = shop.act(shop.observe().observationId, "action" to "tap", "text" to "Buy now", "confirm" to true)
        assertTrue(r.message, r.message.startsWith("Payment stop")); assertTrue(shop.phone.inputs.isEmpty())
    }

    @Test fun openOnMyScreenMovesTheAppsThenClosesTheVirtualScreen() = runTest {
        f.opened()
        val task = f.phone.taskList.single().taskId
        assertTrue(toPhone())
        assertEquals(listOf(task to 0), f.phone.moved); assertEquals(listOf(0), f.phone.taskList.map { it.displayId }); assertEquals(1, f.phone.destroyed)
    }

    @Test fun aMoveThatFailsKeepsTheScreenAndTheWork() = runTest {
        f.opened()
        val stubborn = object : VirtualTaskPort by f.phone { override suspend fun moveTask(taskId: Int, displayId: Int) = false }
        assertFalse(MoveVirtualScreenToPhone(f.session, stubborn)())
        assertEquals(0, f.phone.destroyed); assertEquals(VPhase.User, f.session.state.value.phase)
    }
}
