package com.rishitgoklani.hermes_front_mobile.data.ui

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode

/** AccessibilityNodeInfo -> [UiNode], shared by the main screen, the virtual screen and the virtual screen host process. */
object NodeMapper {
    private const val MAX_DEPTH = 30
    private const val MAX_NODES = 2500

    /** One node without its children. */
    fun shallow(n: AccessibilityNodeInfo): UiNode {
        val r = Rect().also(n::getBoundsInScreen)
        return UiNode(
            text = n.text?.toString().orEmpty(), desc = n.contentDescription?.toString().orEmpty(), id = n.viewIdResourceName.orEmpty(),
            cls = n.className?.toString().orEmpty(), pkg = n.packageName?.toString().orEmpty(),
            left = r.left, top = r.top, right = r.right, bottom = r.bottom, clickable = n.isClickable, scrollable = n.isScrollable,
            editable = n.isEditable, enabled = n.isEnabled, focused = n.isFocused, checked = if (n.isCheckable) n.isChecked else null,
            password = n.isPassword,
        )
    }

    /** The node and its visible descendants, bounded in depth and count. */
    fun tree(n: AccessibilityNodeInfo, depth: Int = 0, count: IntArray = intArrayOf(0)): UiNode {
        count[0]++
        val kids = if (depth > MAX_DEPTH || count[0] > MAX_NODES) emptyList()
        else (0 until n.childCount).mapNotNull { i -> n.getChild(i)?.takeIf { it.isVisibleToUser }?.let { tree(it, depth + 1, count) } }
        return shallow(n).copy(children = kids)
    }

    /** Several window roots as one tree, topmost first, so a dialog is listed before what it covers. */
    fun windows(roots: List<AccessibilityNodeInfo>): UiNode? {
        if (roots.isEmpty()) return null
        val count = intArrayOf(0)
        val trees = roots.map { tree(it, 0, count) }
        return trees.singleOrNull() ?: UiNode(pkg = trees.first().pkg, left = 0, top = 0,
            right = trees.maxOf { it.right }, bottom = trees.maxOf { it.bottom }, children = trees)
    }
}
