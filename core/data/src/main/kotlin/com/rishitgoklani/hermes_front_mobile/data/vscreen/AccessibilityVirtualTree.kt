package com.rishitgoklani.hermes_front_mobile.data.vscreen

import android.os.Build
import com.rishitgoklani.hermes_front_mobile.data.ui.DeskbotAccessibilityService
import com.rishitgoklani.hermes_front_mobile.data.ui.NodeMapper
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualTreeSource

/** First rung: our accessibility service already tracks the windows of every display; only the asked display's windows are read. */
class AccessibilityVirtualTree : VirtualTreeSource {
    override suspend fun tree(display: VDisplay): UiNode? {
        if (Build.VERSION.SDK_INT < 33) return null
        val service = DeskbotAccessibilityService.instance ?: return null
        val windows = service.getWindowsOnAllDisplays().get(display.id) ?: return null
        return NodeMapper.windows(windows.sortedByDescending { it.layer }.mapNotNull { it.root })
    }
}
