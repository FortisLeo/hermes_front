package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiTree
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/** An action with the element it will land on, on the screen as it is now. */
data class PlannedAction(val action: VAction, val screen: UiNode?, val element: UiNode?, val x: Int = 0, val y: Int = 0)

/**
 * One tap, swipe, text or key on the virtual screen. The action must name the latest observation, and it is checked against the screen
 * as it is now: if another app is there, or the thing under the finger changed, nothing is done. The reply carries a fresh observation.
 */
class ActOnVirtualScreen(
    private val session: VirtualScreenSession,
    private val settleMs: Long = 700,
) {
    suspend operator fun invoke(args: JsonObject): ActionResult = session.agent { fence ->
        val display = session.requireDisplay()
        val action = VActionParser.parse(args, display)
        val seen = session.observation()
        if (seen == null || args.text("observation_id") != seen.id) throw VScreenException(VirtualScreenSession.STALE)
        val now = session.readTree(display)
        if (seen.tree != null && now?.pkg != seen.packageName) throw VScreenException(VirtualScreenSession.STALE)
        val planned = plan(action, seen.tree, now)
        fence.check()
        if (!perform(planned)) throw VScreenException("The virtual screen did not take that ${verb(action)}.")
        delay(settleMs)
        val (text, data) = VirtualScreenSession.describe(session.look(display), display)
        ActionResult.completed("${done(planned)}\n$text", data)
    }

    private fun plan(action: VAction, seen: UiNode?, now: UiNode?): PlannedAction = when (action) {
        is VAction.Tap -> when (val target = action.target) {
            is VTarget.Element -> {
                val hit = now?.let { UiTree.find(it, target.query).getOrNull(target.query.index) } ?: throw VScreenException("Nothing on the virtual screen matches that.")
                PlannedAction(action, now, hit, hit.centerX, hit.centerY)
            }
            is VTarget.Point -> {
                val under = PaymentGuard.nodeAt(now, target.x, target.y)
                if (under?.label != PaymentGuard.nodeAt(seen, target.x, target.y)?.label) throw VScreenException(VirtualScreenSession.STALE)
                PlannedAction(action, now, under, target.x, target.y)
            }
        }
        is VAction.Swipe -> PlannedAction(action, now, PaymentGuard.nodeAt(now, action.x1, action.y1), action.x1, action.y1)
        else -> PlannedAction(action, now, now?.let { UiTree.flatten(it).firstOrNull { n -> n.focused } })
    }

    private suspend fun perform(p: PlannedAction): Boolean = when (val a = p.action) {
        is VAction.Tap -> session.input.tap(p.x, p.y, if (a.long) 800 else 60)
        is VAction.Swipe -> session.input.swipe(a.x1, a.y1, a.x2, a.y2)
        is VAction.Type -> session.input.typeText(a.value)
        is VAction.Press -> session.input.key(a.key)
    }

    private fun verb(a: VAction) = when (a) { is VAction.Tap -> "tap"; is VAction.Swipe -> "swipe"; is VAction.Type -> "text"; is VAction.Press -> "key" }

    private fun done(p: PlannedAction) = when (val a = p.action) {
        is VAction.Tap -> (if (a.long) "Long pressed" else "Tapped") + (p.element?.label?.takeIf { it.isNotEmpty() }?.let { " \"${it.take(40)}\"" } ?: " ${p.x}, ${p.y}") + "."
        is VAction.Swipe -> "Swiped."
        is VAction.Type -> "Typed ${a.value.length} characters."
        is VAction.Press -> "Pressed ${a.key.name.lowercase()}."
    }
}
