package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

/**
 * One tap, swipe, text or key on the virtual screen. The action must name the latest observation, and it is checked against the screen
 * as it is now: if another app is there, or the thing under the finger changed, nothing is done. [VScreenSafety] has the last word
 * (payments, secrets, apps that are off limits, unreadable screens). The reply carries a fresh observation.
 */
class ActOnVirtualScreen(
    private val session: VirtualScreenSession,
    private val safety: VScreenSafety,
    private val progress: ProgressReporter,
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
        safety.actionRefusal(planned, args.flag("confirm"))?.let { throw VScreenRefused(it) }
        fence.check()
        if (!perform(planned)) throw VScreenException("The virtual screen did not take that ${verb(action)}.")
        val update = progress.acted(args.number("step_done"), args.text("note").orEmpty())?.let { "$it\n" }.orEmpty()
        delay(settleMs)
        val after = session.look(display)
        session.requireStillOpen(display, fence)
        safety.readRefusal(after.tree)?.let { throw VScreenRefused(VirtualScreenSession.denied("${done(planned)} $it")) }
        val (text, data) = VirtualScreenSession.describe(after, display)
        ActionResult.completed("${done(planned)}\n$update$text", data)
    }

    /** The plan on the screen as it is now; a point whose content changed since the look is stale. */
    private fun plan(action: VAction, seen: UiNode?, now: UiNode?): PlannedAction {
        val planned = VActionPlanner.plan(action, now)
        val target = (action as? VAction.Tap)?.target as? VTarget.Point
        if (target != null && planned.element?.label != PaymentGuard.nodeAt(seen, target.x, target.y)?.label) throw VScreenException(VirtualScreenSession.STALE)
        return planned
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
