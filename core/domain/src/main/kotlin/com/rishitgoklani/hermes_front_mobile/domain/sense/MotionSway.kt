package com.rishitgoklani.hermes_front_mobile.domain.sense

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * How the phone is leaning and being pushed right now, in screen coordinates (x right, y up, z toward the viewer).
 * [leanX]/[leanY] are the change from the way the phone has been resting, in g; [pushX]..[pushZ] its own acceleration, in g.
 */
data class Sway(val leanX: Float = 0f, val leanY: Float = 0f, val pushX: Float = 0f, val pushY: Float = 0f, val pushZ: Float = 0f) {
    val isStill get() = this == Still

    companion object { val Still = Sway() }
}

/** Turns accelerometer samples into [Sway]. A phone left leaning on a stand settles back to still. */
class SwayTracker(private val deadZone: Float = 0.03f) {
    private val fast = GravityFilter(timeConstantMs = 120f)
    private val rest = GravityFilter(timeConstantMs = 6_000f)

    /** [rotationDegrees] is the display rotation (0, 90, 180, 270): sensor axes belong to the device, not to the screen. */
    fun feed(s: AccelSample, rotationDegrees: Int = 0): Sway {
        fast.feed(s); rest.feed(s)
        val lean = screen(fast.gravity[0] - rest.gravity[0], fast.gravity[1] - rest.gravity[1], rotationDegrees)
        val push = screen(fast.linear[0], fast.linear[1], rotationDegrees)
        return Sway(clean(lean.first), clean(lean.second), clean(push.first), clean(push.second), clean(fast.linear[2]))
    }

    private fun screen(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (((rotation % 360) + 360) % 360) {
        90 -> -y to x
        180 -> -x to -y
        270 -> y to -x
        else -> x to y
    }

    /** In g, clamped, rounded to 0.01 so that sensor noise does not keep the renderer awake. */
    private fun clean(metresPerSecond2: Float): Float {
        val g = (metresPerSecond2 / 9.81f).coerceIn(-1.5f, 1.5f)
        return if (abs(g) < deadZone) 0f else (g * 100).roundToInt() / 100f
    }
}
