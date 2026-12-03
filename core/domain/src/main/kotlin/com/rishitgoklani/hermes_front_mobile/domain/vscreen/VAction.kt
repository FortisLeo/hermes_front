package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.SwipePlanner
import com.rishitgoklani.hermes_front_mobile.domain.bridge.capabilities.parseDirection
import com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiQuery
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiTree
import kotlinx.serialization.json.JsonObject

/** Where a tap goes: an element described by its text, or a point on the virtual screen. */
sealed interface VTarget {
    data class Element(val query: UiQuery) : VTarget
    data class Point(val x: Int, val y: Int) : VTarget
}

/** What the agent asks to do. */
sealed interface VAction {
    data class Tap(val target: VTarget, val long: Boolean = false) : VAction
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : VAction
    data class Type(val value: String) : VAction
    data class Press(val key: VKey) : VAction
}

/** An action with the element it will land on, on the screen as it is now. */
data class PlannedAction(val action: VAction, val screen: UiNode?, val element: UiNode?, val x: Int = 0, val y: Int = 0)

/** Finds on [PlannedAction.screen] what an action will touch. Throws [VScreenException] when the named element is not there. */
object VActionPlanner {
    fun plan(action: VAction, screen: UiNode?): PlannedAction = when (action) {
        is VAction.Tap -> when (val target = action.target) {
            is VTarget.Element -> {
                val hit = screen?.let { UiTree.find(it, target.query).getOrNull(target.query.index) } ?: throw VScreenException("Nothing on the virtual screen matches that.")
                PlannedAction(action, screen, hit, hit.centerX, hit.centerY)
            }
            is VTarget.Point -> PlannedAction(action, screen, PaymentGuard.nodeAt(screen, target.x, target.y), target.x, target.y)
        }
        is VAction.Swipe -> PlannedAction(action, screen, PaymentGuard.nodeAt(screen, action.x1, action.y1), action.x1, action.y1)
        else -> PlannedAction(action, screen, screen?.let { UiTree.flatten(it).firstOrNull { n -> n.focused && n.editable } })
    }
}

/** Tool arguments -> [VAction]. Throws [VScreenException] with a sentence saying what is missing. */
object VActionParser {
    fun parse(a: JsonObject, display: VDisplay): VAction {
        fun point(kx: String, ky: String): Pair<Int, Int>? {
            val x = a.number(kx) ?: return null
            val y = a.number(ky) ?: return null
            if (x !in 0 until display.width || y !in 0 until display.height) throw VScreenException("Point $x, $y is outside the virtual screen.")
            return x to y
        }
        return when (val action = a.text("action")?.lowercase()) {
            "tap", "long_press" -> {
                val query = UiQuery(text = a.text("text"), id = a.text("id"), desc = a.text("desc"), index = a.number("index") ?: 0)
                val target = if (query.text != null || query.id != null || query.desc != null) VTarget.Element(query)
                else point("x", "y")?.let { VTarget.Point(it.first, it.second) } ?: throw VScreenException("Say what to tap: text, desc, id, or x and y.")
                VAction.Tap(target, action == "long_press")
            }
            "swipe" -> {
                val from = point("x", "y")
                if (from != null) {
                    val to = point("x2", "y2") ?: throw VScreenException("A swipe from a point needs x2 and y2.")
                    VAction.Swipe(from.first, from.second, to.first, to.second)
                } else {
                    val direction = parseDirection(a.text("direction")) ?: throw VScreenException("A swipe needs a direction or x, y, x2 and y2.")
                    val c = SwipePlanner.plan(direction, display.width, display.height)
                    VAction.Swipe(c[0], c[1], c[2], c[3])
                }
            }
            "type" -> {
                val value = a.text("value")?.takeIf { it.isNotEmpty() } ?: throw VScreenException("Typing needs value, the text to type.")
                if (value.length > HostDispatcher.MAX_TEXT) throw VScreenException("That is too much text to type at once.")
                VAction.Type(value)
            }
            "key" -> VAction.Press(VKey.entries.firstOrNull { it.name.equals(a.text("key"), true) }
                ?: throw VScreenException("key must be one of back, enter, delete, tab, escape, up, down, left or right."))
            else -> throw VScreenException("Unknown action ${action.orEmpty()}.")
        }
    }
}
