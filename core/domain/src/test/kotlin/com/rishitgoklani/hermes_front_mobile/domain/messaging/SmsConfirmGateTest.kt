package com.rishitgoklani.hermes_front_mobile.domain.messaging

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.eval.CallSource
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class SmsConfirmGateTest {
    private var now = 0L
    private var sent = 0
    private val gate = SmsConfirmGate(ActionExecutor { sent++; ActionResult.completed("sent") }, clock = { now })
    private fun args(confirm: Boolean = true, text: String = "late") = buildJsonObject { put("to", "98765 43210"); put("text", text); put("confirm", confirm) }
    private fun model(confirm: Boolean = true, text: String = "late") = runBlocking { withContext(CallSource(CallSource.BRIDGE)) { gate.execute(args(confirm, text)) } }

    @Test fun aFirstCallIsHeldBackEvenWithConfirm() { assertEquals(ActionResult.DENIED, model().status); assertEquals(0, sent) }

    @Test fun anImmediateRepeatIsStillHeld() { model(); now += 500; assertEquals(ActionResult.DENIED, model().status); assertEquals(0, sent) }

    @Test fun sendsOnceTheUserHadTimeToAnswer() { model(); now += 5_000; assertEquals(ActionResult.COMPLETED, model().status); assertEquals(1, sent) }

    @Test fun aSendIsNotReusable() { model(); now += 5_000; model(); now += 5_000; assertEquals(ActionResult.DENIED, model().status); assertEquals(1, sent) }

    @Test fun aChangedTextNeedsItsOwnYes() { model(); now += 5_000; assertEquals(ActionResult.DENIED, model(text = "very late").status); assertEquals(0, sent) }

    @Test fun withoutConfirmItNeverSends() { model(false); now += 5_000; assertEquals(ActionResult.DENIED, model(false).status) }

    @Test fun aStaleHoldExpires() { model(); now += 3 * 60_000; assertEquals(ActionResult.DENIED, model().status); assertEquals(0, sent) }

    @Test fun theAppsOwnRoutinesPassThrough() = runBlocking { assertEquals(ActionResult.COMPLETED, gate.execute(args()).status) }
}
