package com.rishitgoklani.hermes_front_mobile.data.ui

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.rishitgoklani.hermes_front_mobile.domain.macro.UserAction

/** Holds the live instance so [AccessibilityUiAutomation] can drive it. Events are only used for foreground tracking. */
class DeskbotAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() { super.onServiceConnected(); instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // What happens on the agent's virtual screen is not the user switching apps or showing something.
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !offMainScreen(event)) lastPackage = event.packageName?.toString()
        // Teach by showing: only while someone is listening; otherwise nothing about the user's actions is read.
        val listener = onUserAction
        if (event != null && listener != null && !offMainScreen(event)) userActionOf(event)?.let(listener)
    }
    override fun onKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN && event.repeatCount == 0 && comboDetector.onPress()) onKillCombo?.invoke()
        return false // never consume: normal volume behaviour stays
    }
    override fun onInterrupt() {}
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    private fun offMainScreen(e: AccessibilityEvent): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 33) return false
        val display = e.source?.window?.displayId ?: return false
        return display != android.view.Display.DEFAULT_DISPLAY
    }

    private fun userActionOf(e: AccessibilityEvent): UserAction? {
        val pkg = e.packageName?.toString() ?: return null
        return when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> UserAction.Screen(pkg)
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> {
                val node = e.source
                UserAction.Click(pkg, e.text.joinToString(" ").trim().ifEmpty { node?.text?.toString().orEmpty() },
                    (e.contentDescription ?: node?.contentDescription)?.toString().orEmpty(), node?.viewIdResourceName.orEmpty(), e.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                val node = e.source
                val secret = e.isPassword || node?.isPassword == true
                UserAction.Typed(pkg, if (secret) "" else e.text.joinToString("").ifEmpty { node?.text?.toString().orEmpty() }, node?.viewIdResourceName.orEmpty(), secret)
            }
            else -> null
        }
    }

    companion object {
        @Volatile var onUserAction: ((UserAction) -> Unit)? = null
        @Volatile var instance: DeskbotAccessibilityService? = null
        @Volatile var lastPackage: String? = null
        @Volatile var onKillCombo: (() -> Unit)? = null
        private val comboDetector = com.rishitgoklani.hermes_front_mobile.domain.safety.KeyComboDetector()
    }
}
