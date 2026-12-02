package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Port: whether the user could watch the virtual screen right now. Returns what stands in the way, or null. */
fun interface ScreenViewer { fun blocker(): String? }

/** The agent never works where it cannot be watched and stopped. */
class WatchableGate(private val viewer: ScreenViewer) : AgentGate {
    override suspend fun refusal(): String? = viewer.blocker()
}

enum class PreviewButton(val label: String) { TakeOver("Take over"), HandBack("Hand back"), Back("Back"), ToPhone("Open on my screen"), Stop("Stop") }

/** What the preview window shows for a state; null hides it. [touchable]: the picture takes the user's finger. */
data class PreviewUi(val title: String, val status: String, val buttons: List<PreviewButton>, val touchable: Boolean) {
    companion object {
        fun of(state: VScreenState): PreviewUi? = when (state.phase) {
            VPhase.Closed -> null
            VPhase.Agent -> PreviewUi("Deskbot's screen: ${state.app}", state.progress.brief() ?: state.goal.ifBlank { "Working" }, listOf(PreviewButton.TakeOver, PreviewButton.Stop), false)
            VPhase.User -> PreviewUi("Your turn: ${state.app}", "Deskbot is waiting. Tap and swipe the picture.",
                listOf(PreviewButton.Back, PreviewButton.HandBack, PreviewButton.ToPhone, PreviewButton.Stop), true)
        }
    }
}

/** Finger on the preview picture -> point on the virtual screen. The picture is fitted into the view and centred. */
object PreviewGeometry {
    fun toDisplay(viewX: Float, viewY: Float, viewWidth: Int, viewHeight: Int, display: VDisplay): Pair<Int, Int>? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        val scale = minOf(viewWidth.toFloat() / display.width, viewHeight.toFloat() / display.height)
        val x = (viewX - (viewWidth - display.width * scale) / 2) / scale
        val y = (viewY - (viewHeight - display.height * scale) / 2) / scale
        if (x < 0 || y < 0 || x > display.width || y > display.height) return null
        return x.roundToInt().coerceAtMost(display.width - 1) to y.roundToInt().coerceAtMost(display.height - 1)
    }

    /** A finger that moved less than [slop] view pixels tapped; otherwise it swiped. */
    fun isTap(downX: Float, downY: Float, upX: Float, upY: Float, slop: Float) = abs(upX - downX) <= slop && abs(upY - downY) <= slop
}

/** Port: where the preview window is on the user's screen as left, top, right, bottom, or null when it is not shown. */
fun interface PreviewArea { fun bounds(): IntArray? }

/**
 * Decorator on the main-screen touch tools: a point inside the preview window is refused, so no agent can press Hand back for the user.
 * (The window also ignores that button for touches that do not come from a real touchscreen.)
 */
class PreviewAreaGuard(private val tool: String, private val delegate: ActionExecutor, private val area: PreviewArea) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult {
        val box = area.bounds() ?: return delegate.execute(args)
        fun inside(x: Int?, y: Int?) = x != null && y != null && x in box[0]..box[2] && y in box[1]..box[3]
        val hit = when (tool) {
            "shell" -> shellPoint.findAll(args.text("cmd").orEmpty()).any { m ->
                val n = m.groupValues[2].trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull()?.toInt() }
                inside(n.getOrNull(0), n.getOrNull(1)) || inside(n.getOrNull(2), n.getOrNull(3))
            }
            else -> inside(args.number("x"), args.number("y")) || inside(args.number("x1"), args.number("y1")) || inside(args.number("x2"), args.number("y2"))
        }
        return if (hit) ActionResult(ActionResult.DENIED, BUTTONS_ARE_THE_USERS) else delegate.execute(args)
    }

    companion object {
        val TOOLS = setOf("ui_click", "ui_swipe", "ui_drag", "shell")
        const val BUTTONS_ARE_THE_USERS = "That is my virtual screen's window, and its buttons are yours to press, not mine."
        private val shellPoint = Regex("""\binput\s+(?:touchscreen\s+)?(tap|swipe|draganddrop|motionevent\s+\w+)\s+([\d.\s]+)""")
    }
}
