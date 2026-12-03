package com.rishitgoklani.hermes_front_mobile.data.vscreen

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.ScreenViewer

/** The user can watch only if the preview window may be drawn over other apps and the phone is awake and unlocked. */
class AndroidScreenViewer(
    private val context: Context,
    private val canDraw: () -> Boolean = { Settings.canDrawOverlays(context) },
    private val awake: () -> Boolean = { context.getSystemService(PowerManager::class.java).isInteractive },
    private val locked: () -> Boolean = { context.getSystemService(KeyguardManager::class.java).isKeyguardLocked },
) : ScreenViewer {
    override fun blocker(): String? = when {
        !canDraw() -> "I need permission to display over other apps, so you can watch my screen and stop me. Allow it under Phone setup."
        !awake() || locked() -> "Your phone is locked, so you could not watch. Unlock it and ask me again."
        else -> null
    }
}
