package com.rishitgoklani.hermes_front_mobile.domain.eval

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentGuardTest {
    private val screen = UiNode(children = listOf(
        UiNode(text = "Place order", left = 100, top = 900, right = 500, bottom = 1000, clickable = true),
        UiNode(text = "Add to cart", left = 100, top = 400, right = 500, bottom = 500, clickable = true),
        UiNode(desc = "UPI PIN", id = "pin", editable = true, focused = true, left = 0, top = 1200, right = 600, bottom = 1300),
    ))
    private fun args(vararg p: Pair<String, Any>) = buildJsonObject { p.forEach { (k, v) -> when (v) { is Int -> put(k, v); is Boolean -> put(k, v); else -> put(k, v.toString()) } } }
    private suspend fun hit(tool: String, a: JsonObject) = PaymentGuard.target(tool, a) { screen }

    @Test fun matchesEnglishPaymentWordsCaseInsensitively() {
        listOf("Pay now", "PLACE ORDER", "Buy Now", "Confirm payment", "Proceed to pay", "Complete purchase", "Pay with UPI", "upi").forEach { assertNotNull(it, PaymentGuard.match(it)) }
    }
    @Test fun matchesHindiAndHinglish() {
        listOf("भुगतान करें", "अभी खरीदें", "ऑर्डर करें", "payment karo", "abhi kharido", "order karo").forEach { assertNotNull(it, PaymentGuard.match(it)) }
    }
    @Test fun doesNotMatchShoppingSteps() {
        listOf("Add to cart", "Checkout", "Payment methods", "Paypal settings", "Search", "Order summary").forEach { assertNull(it, PaymentGuard.match(it)) }
    }
    @Test fun clickByTextIsCaught() = runTest { assertNotNull(hit("ui_click", args("text" to "Place order"))); assertNull(hit("ui_click", args("text" to "Add to cart"))) }
    @Test fun clickByCoordinatesResolvesTheNodeUnderTheFinger() = runTest { assertNotNull(hit("ui_click", args("x" to 300, "y" to 950))); assertNull(hit("ui_click", args("x" to 300, "y" to 450))) }
    @Test fun shellInputTapResolvesTheNode() = runTest { assertNotNull(hit("shell", args("cmd" to "input tap 300 950"))); assertNull(hit("shell", args("cmd" to "input tap 300 450"))) }
    @Test fun intentWithUpiUriIsCaught() = runTest { assertNotNull(hit("intent_start", args("action" to "android.intent.action.VIEW", "uri" to "upi://pay?pa=x@y"))) }
    @Test fun typingIntoAPinFieldIsCaught() = runTest { assertNotNull(hit("ui_type", args("text" to "1234"))) }
    @Test fun otherToolsAreIgnored() = runTest { assertNull(hit("battery", args())) }

    @Test fun productionNeedsConfirmAndThenRuns() = runTest {
        var ran = 0
        val ex = PaymentConfirmExecutor("ui_click", { ran++; ActionResult.completed("tapped") }) { screen }
        assertEquals(ActionResult.DENIED, ex.execute(args("text" to "Pay now")).status); assertEquals(0, ran)
        assertEquals("completed", ex.execute(args("text" to "Pay now", "confirm" to true)).status); assertEquals(1, ran)
        assertEquals("completed", ex.execute(args("text" to "Add to cart")).status)
    }
}
