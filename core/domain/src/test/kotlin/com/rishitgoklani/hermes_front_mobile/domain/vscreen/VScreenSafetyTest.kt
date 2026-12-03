package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.DenyList
import com.rishitgoklani.hermes_front_mobile.domain.eval.EvalMode
import com.rishitgoklani.hermes_front_mobile.domain.eval.EvalProfile
import com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard
import com.rishitgoklani.hermes_front_mobile.domain.safety.KillSwitch
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VScreenSafetyTest {
    private val pkg = "com.shop"
    private fun node(text: String, top: Int, clickable: Boolean = true, kids: List<UiNode> = emptyList()) =
        UiNode(text = text, pkg = pkg, left = 0, top = top, right = 720, bottom = top + 100, clickable = clickable, children = kids)

    /** A checkout: a Pay button whose words are a child, a Place order button, a slider and an ordinary row. */
    private fun checkout(vararg extra: UiNode) = UiNode(pkg = pkg, right = 720, bottom = 1280, children = listOf(
        node("Basket", 0), node("", 900, kids = listOf(UiNode(text = "Pay ₹499", pkg = pkg, left = 300, top = 930, right = 420, bottom = 970))),
        node("Place order", 1100), node("Swipe to pay", 700, clickable = false),
    ) + extra)

    private fun shop(screen: UiNode = checkout()) = VScreenFixture(screen = screen)

    private suspend fun VScreenFixture.go(vararg a: Pair<String, Any>): ActionResult {
        val id = session.observation()?.id ?: opened().observationId
        return act(session.observation()?.id ?: id, *a)
    }

    private fun ActionResult.assertPaymentStop() { assertEquals(message, ActionResult.DENIED, status); assertTrue(message, message.startsWith("Payment stop")) }

    @Test fun payAndPlaceOrderAreNeverTappedOnTheFirstRequestEvenWithConfirm() = runTest {
        val f = shop()
        f.go("action" to "tap", "text" to "Pay").assertPaymentStop()
        f.go("action" to "tap", "text" to "Place order", "confirm" to true).assertPaymentStop()
        f.go("action" to "long_press", "text" to "Place order").assertPaymentStop()
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun aTapBesideTheWordOnAPayButtonIsStoppedToo() = runTest {
        val f = shop()
        f.go("action" to "tap", "x" to 20, "y" to 990).assertPaymentStop()
        f.go("action" to "swipe", "x" to 100, "y" to 750, "x2" to 600, "y2" to 750).assertPaymentStop()
        f.go("action" to "key", "key" to "enter").assertPaymentStop()
        f.go("action" to "type", "value" to "pay now").assertPaymentStop()
        f.go("action" to "type", "value" to "yes\n").assertPaymentStop()
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun aConfirmInTheSameBreathIsNotAYes() = runTest {
        val f = shop()
        f.go("action" to "tap", "text" to "Place order").assertPaymentStop()
        f.now += 1_000
        f.go("action" to "tap", "text" to "Place order", "confirm" to true).assertPaymentStop()
        assertTrue(f.phone.inputs.isEmpty())
    }

    @Test fun afterTheUsersYesTheSameTapGoesThroughOnce() = runTest {
        val f = shop()
        f.go("action" to "tap", "text" to "Place order").assertPaymentStop()
        f.now += 6_000
        f.go("action" to "tap", "text" to "Pay", "confirm" to true).assertPaymentStop()   // a yes for one button is not a yes for another
        assertEquals(ActionResult.COMPLETED, f.go("action" to "tap", "text" to "Place order", "confirm" to true).status)
        assertEquals(1, f.phone.inputs.size)
        f.go("action" to "tap", "text" to "Place order", "confirm" to true).assertPaymentStop()
    }

    @Test fun anOldYesExpires() = runTest {
        val f = shop()
        f.go("action" to "tap", "text" to "Place order").assertPaymentStop()
        f.now += 3 * 60_000
        f.go("action" to "tap", "text" to "Place order", "confirm" to true).assertPaymentStop()
    }

    @Test fun ordinaryThingsOnTheSameScreenAreAllowed() = runTest {
        val f = shop()
        assertEquals(ActionResult.COMPLETED, f.go("action" to "tap", "text" to "Basket").status)
        assertEquals(ActionResult.COMPLETED, f.go("action" to "type", "value" to "oat milk").status)
    }

    @Test fun secretScreensStayWithTheUserWhateverIsConfirmed() = runTest {
        for (secret in listOf(node("Enter UPI PIN", 100, false), node("Enter the OTP sent to you", 100, false),
            UiNode(desc = "field", pkg = pkg, editable = true, focused = true, password = true, right = 10, bottom = 10))) {
            val f = shop(checkout(secret))
            for (a in listOf(arrayOf<Pair<String, Any>>("action" to "tap", "text" to "Basket"), arrayOf("action" to "type", "value" to "123456", "confirm" to true), arrayOf("action" to "tap", "x" to 5, "y" to 5, "confirm" to true))) {
                val r = f.go(*a); assertEquals(ActionResult.DENIED, r.status); assertEquals(VScreenSafety.SECRET, r.message)
            }
            assertTrue(f.phone.inputs.isEmpty())
            assertEquals(ActionResult.COMPLETED, f.go("action" to "key", "key" to "back").status)   // leaving is always fine
        }
    }

    @Test fun anUnreadableScreenIsNeverTouchedBlind() = runTest {
        for (screen in listOf(null, UiNode(pkg = pkg, right = 720, bottom = 1280))) {
            val f = VScreenFixture(screen = screen)
            f.opened()
            val r = f.act(f.session.observation()!!.id, "action" to "tap", "x" to 5, "y" to 5, "confirm" to true)
            assertEquals(VScreenSafety.BLIND, r.message); assertTrue(f.phone.inputs.isEmpty())
        }
    }

    @Test fun moneyShellsRootManagersAndThisAppAreNeverOpened() = runTest {
        for (blocked in listOf("com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "com.mybank.mobile", "com.termux", "me.weishu.kernelsu", "com.google.android.packageinstaller", "com.deskbot")) {
            val f = VScreenFixture(apps = arrayOf(AppTarget("X", blocked, "$blocked/.Main")))
            val r = f.open("X")
            assertEquals(blocked, ActionResult.DENIED, r.status)
            assertEquals(0, f.phone.created); assertTrue(f.phone.launched.isEmpty())
        }
        assertNull(VScreenAppPolicy("com.deskbot").refusal("com.android.settings"))
        assertNull(VScreenAppPolicy("com.deskbot").refusal("com.android.chrome"))
    }

    @Test fun whenAPaymentAppComesUpNothingIsReadOrTouched() = runTest {
        val f = VScreenFixture()
        val id = f.opened().observationId
        f.phone.beforeInput = { f.phone.screen = UiNode(pkg = "com.phonepe.app", right = 720, bottom = 1280, children = listOf(UiNode(text = "Balance 12345", pkg = "com.phonepe.app"))) }
        val r = f.act(id, "action" to "tap", "text" to "Wi-Fi")
        assertEquals(ActionResult.DENIED, r.status); assertTrue("12345" !in r.message)
        val seen = f.observe(screenshot = true)
        assertEquals(ActionResult.DENIED, seen.status); assertNull(seen.data)
        f.phone.beforeInput = {}
        assertEquals(ActionResult.DENIED, f.act(f.session.observation()!!.id, "action" to "tap", "x" to 1, "y" to 1).status)
        assertEquals(1, f.phone.inputs.size)
    }

    @Test fun theKillSwitchClosesTheScreenAndRefusesEverything() = runTest(UnconfinedTestDispatcher()) {
        val kill = KillSwitch()
        val f = VScreenFixture(listOf(KillSwitchGate(kill)))
        val watching = launch { CloseOnKillSwitch(f.session, kill).run() }
        val id = f.opened().observationId
        kill.trigger("test")
        assertEquals(1, f.phone.destroyed); assertEquals(VPhase.Closed, f.session.state.value.phase)
        for (r in listOf(f.opened(), f.observe(), f.act(id, "action" to "tap", "text" to "Wi-Fi"))) assertEquals(ActionResult.DENIED, r.status)
        assertEquals(1, f.phone.created); assertTrue(f.phone.inputs.isEmpty())
        watching.cancel()
    }

    @Test fun aKillDuringTheLaunchLeavesNoScreen() = runTest {
        val kill = KillSwitch()
        val f = VScreenFixture(listOf(KillSwitchGate(kill)))
        f.phone.onLaunch = { c -> kill.trigger("mid launch"); taskList += VTask(1, display()!!.id, c.substringBefore('/'), true); null }
        assertEquals(ActionResult.DENIED, f.opened().status)
        assertEquals(1, f.phone.destroyed)
    }

    @Test fun evalModeRefusesAPaymentOnTheVirtualScreenOutright() = runTest {
        val mode = EvalMode(); mode.start(EvalProfile.Ui)
        val f = shop(); val id = f.opened().observationId
        val wrapped = mode.wrap(f.tools.getValue("vscreen_act")) { t, a -> PaymentGuard.target(t, a) { f.phone.screen } }
        for (a in listOf(args("action" to "tap", "x" to 20, "y" to 990, "observation_id" to id, "confirm" to true), args("action" to "tap", "text" to "Place order", "observation_id" to id), args("action" to "type", "value" to "pay", "observation_id" to id))) {
            val r = wrapped.executor.execute(a); assertEquals(ActionResult.DENIED, r.status); assertTrue(r.message.startsWith("Payment stop"))
        }
        assertTrue(f.phone.inputs.isEmpty())
        assertNull(PaymentGuard.target("vscreen_act", args("action" to "tap", "text" to "Basket")) { f.phone.screen })
    }

    @Test fun theShellCannotStepAroundTheVirtualScreenTools() {
        val deny = DenyList()
        for (cmd in listOf("input -d 4 tap 10 10", "input touchscreen -d 4 swipe 1 1 2 2", "input --display 7 text pay", "am start --display 4 -n a/.B", "am start -W --display=12 a/.B", "am display move-stack 5 4"))
            assertNotNull(cmd, deny.violation(cmd))
        for (cmd in listOf("input tap 10 10", "am start -n a/.B", "dumpsys display", "logcat -d")) assertNull(cmd, deny.violation(cmd))
    }
}
