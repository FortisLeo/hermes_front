package com.rishitgoklani.hermes_front_mobile.domain.avatar.floating

/** Window position of the bubble's top-left corner, in pixels. */
data class BubblePos(val x: Int, val y: Int)

/** Pure geometry of the floating avatar: default spot, clamping on screen, edge snapping and the dismiss zone. All in pixels. */
object BubbleGeometry {
    /** Bottom-right with a margin. */
    fun defaultPos(screenW: Int, screenH: Int, w: Int, h: Int, margin: Int): BubblePos = clamp(BubblePos(screenW - w - margin, screenH - h - margin), screenW, screenH, w, h)

    fun clamp(p: BubblePos, screenW: Int, screenH: Int, w: Int, h: Int): BubblePos =
        BubblePos(p.x.coerceIn(0, maxOf(0, screenW - w)), p.y.coerceIn(0, maxOf(0, screenH - h)))

    /** After a drag the bubble settles against the nearer side edge. */
    fun snap(p: BubblePos, screenW: Int, screenH: Int, w: Int, h: Int, margin: Int): BubblePos {
        val c = clamp(p, screenW, screenH, w, h)
        val left = c.x + w / 2 < screenW / 2
        return clamp(BubblePos(if (left) margin else screenW - w - margin, c.y), screenW, screenH, w, h)
    }

    /** The dismiss target: a circle of [radius] centred horizontally at the bottom of the screen. */
    fun inDismissZone(p: BubblePos, w: Int, h: Int, screenW: Int, screenH: Int, radius: Int): Boolean {
        val dx = (p.x + w / 2) - screenW / 2; val dy = (p.y + h / 2) - (screenH - radius)
        return dx.toLong() * dx + dy.toLong() * dy <= radius.toLong() * radius
    }

    /** True when the finger moved at most [slop] pixels in total: a tap, not a drag. */
    fun isTap(downX: Float, downY: Float, upX: Float, upY: Float, slop: Float): Boolean = kotlin.math.hypot(upX - downX, upY - downY) <= slop
}
