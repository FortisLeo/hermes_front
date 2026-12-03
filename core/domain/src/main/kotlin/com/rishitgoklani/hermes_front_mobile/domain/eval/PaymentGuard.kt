package com.rishitgoklani.hermes_front_mobile.domain.eval

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiQuery
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiTree
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VActionParser
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VActionPlanner
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VScreenPayment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Payment hard stop. Spending money is the user's decision, never the model's: a tap, typed text, intent or shell `input` whose target
 * (or the on-screen node it lands on) reads like "Pay", "Place order", "Buy now", "UPI" ... is refused. Matching is case-insensitive and
 * covers common Hindi and Hinglish wording. In eval mode it is refused outright ([evalStop]); in production it needs confirm=true,
 * which the model may only send after the user said yes ([PaymentConfirmExecutor]).
 */
object PaymentGuard {
    private val pattern = Regex(
        listOf(
            """\bpay\b""", """place\s+(your\s+)?order""", """buy\s+now""", """confirm\s+(payment|order|and\s+pay)""",
            """proceed\s+to\s+pay""", """complete\s+(purchase|payment|order)""", """make\s+payment""", """\bupi\b""", """\bpay(ment)?\s+karo\b""",
            """\bbhugtan\b""", """order\s+(karo|kijiye|confirm)""", """abhi\s+(kharid|buy)""", """\bkharid(o|en|iye)\b""", """\bpaise\s+(bhejo|do)\b""",
            """भुगतान""", """ऑर्डर\s*(करें|कन्फ़र्म|कन्फर्म)""", """खरीदें""", """पैसे\s*(भेजें|दें)""",
        ).joinToString("|"), RegexOption.IGNORE_CASE,
    )
    /** A control that spends money by being dragged ("Slide to pay"). */
    private val slider = Regex("""\b(slide|swipe|drag)\b.*\b(pay|order|buy|purchase|confirm)\b""", RegexOption.IGNORE_CASE)
    private val payLink = Regex("""\b(upi|tez|phonepe|paytmmp|gpay)://""", RegexOption.IGNORE_CASE)
    /** A swipe that moves less than this many pixels is a tap in disguise. */
    private const val TAP_SLOP = 48

    /** The tools whose calls can spend money, so each is checked before it runs. */
    val TOOLS = setOf("ui_click", "ui_type", "ui_swipe", "ui_drag", "intent_start", "shell")

    private val sensitiveField = Regex("""\b(upi\s*pin|pin|otp|cvv|password)\b|पिन""", RegexOption.IGNORE_CASE)

    /** The payment wording found in [text], or null. */
    fun match(text: String?): String? = text?.let { pattern.find(it)?.value?.trim() }

    fun evalStop(hit: String) =
        "Payment stop: \"$hit\" would spend money, so it was not tapped. Tell the user you reached this step and ask whether to pay; the user pays and enters any PIN or code themselves."

    const val CONFIRM_NEEDED = "This looks like a payment. Ask the user first; only after they say yes, call again with confirm=true. The user enters any UPI PIN or code themselves."

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.n(k: String) = s(k)?.toIntOrNull()

    /** The smallest labelled node that contains (x, y). */
    fun nodeAt(root: UiNode?, x: Int, y: Int): UiNode? =
        root?.let { r -> UiTree.flatten(r).filter { n -> n.label.isNotEmpty() && x in n.left..n.right && y in n.top..n.bottom }.minByOrNull { (it.right - it.left).toLong() * (it.bottom - it.top) } }

    private val shellTap = Regex("""\binput\s+(?:touchscreen\s+)?tap\s+(\d+)\s+(\d+)""")
    private val shellText = Regex("""\binput\s+(?:touchscreen\s+)?text\s+(.*)""")
    private val shellSwipe = Regex("""\binput\s+(?:touchscreen\s+)?(?:swipe|draganddrop)\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)""")

    /** A swipe or drag from (x1,y1) to (x2,y2): a short one counts as a tap on what is there; a long one only on a slide-to-pay control. */
    private suspend fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, screen: suspend () -> UiNode?): String? {
        val label = nodeAt(screen(), x1, y1)?.label ?: return null
        val tap = kotlin.math.abs(x2 - x1) < TAP_SLOP && kotlin.math.abs(y2 - y1) < TAP_SLOP
        return if (tap) match(label) else slider.find(label)?.value
    }

    /**
     * The payment wording behind this call, or null when it is harmless. [screen] reads the current screen only when needed.
     * Checks ui_click (text, desc, id, the node at x,y), ui_type (what is typed, or a PIN/OTP field being filled),
     * intent_start (uri, package, action, extras, payment links), ui_swipe/ui_drag (a tap in disguise, or a slide-to-pay control) and shell `input tap/swipe/text` or a payment link.
     */
    suspend fun target(tool: String, args: JsonObject, screen: suspend () -> UiNode?): String? = when (tool) {
        "ui_click" -> match(args.s("text")) ?: match(args.s("desc")) ?: match(args.s("id")) ?: run {
            val x = args.n("x"); val y = args.n("y")
            if (x != null && y != null) match(nodeAt(screen(), x, y)?.label)
            else screen()?.let { r -> UiTree.find(r, UiQuery(text = args.s("text"), id = args.s("id"), desc = args.s("desc"))).getOrNull(args.n("index") ?: 0)?.let { match(it.label) } }
        }
        "ui_type" -> match(args.s("text")) ?: screen()?.let { r -> UiTree.flatten(r).firstOrNull { it.focused && it.editable && sensitiveField.containsMatchIn(it.label + " " + it.id) } }?.let { "PIN or code field" }
        "vscreen_act" -> match(args.s("text")) ?: match(args.s("desc")) ?: match(args.s("value")) ?: virtualHit(args, screen)
        "ui_swipe", "ui_drag" -> {
            val x = args.n("x1"); val y = args.n("y1"); val x2 = args.n("x2"); val y2 = args.n("y2")
            if (x != null && y != null) gesture(x, y, x2 ?: x, y2 ?: y, screen) else null
        }
        "intent_start" -> listOf(args.s("uri"), args.s("package"), args.s("action"), args["extras"]?.toString()).firstNotNullOfOrNull { match(it) ?: it?.let { v -> payLink.find(v)?.value } }
        "shell" -> {
            val cmd = args.s("cmd").orEmpty()
            payLink.find(cmd)?.value
                ?: shellTap.find(cmd)?.let { m -> match(nodeAt(screen(), m.groupValues[1].toInt(), m.groupValues[2].toInt())?.label) }
                ?: shellSwipe.find(cmd)?.let { m -> val v = m.groupValues.drop(1).map { it.toInt() }; gesture(v[0], v[1], v[2], v[3], screen) }
                ?: shellText.find(cmd)?.let { match(it.groupValues[1]) }
        }
        else -> null
    }
}

/** The same check as the virtual screen's own, for eval mode, which refuses before the tool runs. [screen] is the virtual screen. */
private suspend fun virtualHit(args: JsonObject, screen: suspend () -> UiNode?): String? {
    val tree = screen() ?: return null
    return runCatching { VScreenPayment.hit(VActionPlanner.plan(VActionParser.parse(args, VDisplay(1, tree.right.coerceAtLeast(1), tree.bottom.coerceAtLeast(1))), tree)) }.getOrNull()
}

/** Production decorator: a payment-like tap needs confirm=true (after the user said yes), the same pattern as sms_send. Without it the call is denied. */
class PaymentConfirmExecutor(
    private val tool: String,
    private val delegate: ActionExecutor,
    private val screen: suspend () -> UiNode?,
) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult {
        val c = args["confirm"] as? JsonPrimitive
        val confirmed = c != null && (c.booleanOrNull ?: (c.contentOrNull == "true"))
        if (!confirmed && PaymentGuard.target(tool, args, screen) != null) return ActionResult(ActionResult.DENIED, PaymentGuard.CONFIRM_NEEDED)
        return delegate.execute(args)
    }
}
