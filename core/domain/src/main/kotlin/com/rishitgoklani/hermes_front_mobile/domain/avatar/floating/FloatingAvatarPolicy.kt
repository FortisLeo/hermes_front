package com.rishitgoklani.hermes_front_mobile.domain.avatar.floating

/** Everything that decides whether the floating avatar may show. */
data class FloatingInputs(
    val enabled: Boolean, val overlayAllowed: Boolean, val appVisible: Boolean, val inPip: Boolean,
    val killActive: Boolean, val safeMode: Boolean, val hasAvatar: Boolean, val dismissedUntilOpen: Boolean,
)

/** Pure rule: the avatar floats only while the app is minimised and nothing forbids it. */
object FloatingAvatarPolicy {
    fun shouldShow(i: FloatingInputs): Boolean =
        i.enabled && i.overlayAllowed && !i.appVisible && !i.inPip && !i.killActive && !i.safeMode && i.hasAvatar && !i.dismissedUntilOpen

    /** Why it is hidden, for logs; null when it shows. */
    fun reason(i: FloatingInputs): String? = when {
        shouldShow(i) -> null
        !i.enabled -> "switched off in Settings"
        !i.overlayAllowed -> "needs the display-over-other-apps permission"
        i.appVisible -> "the app is open"
        i.inPip -> "the app is in picture-in-picture"
        i.killActive -> "the kill switch is on"
        i.safeMode -> "safe mode"
        !i.hasAvatar -> "the face is the eyes"
        else -> "dismissed until the app is opened again"
    }

    /** Sentence for the screen section of app_state; null when it is not floating. */
    fun note(i: FloatingInputs): String? = if (shouldShow(i)) "The app is minimised and your 3D avatar floats in the bottom right corner over other apps." else null
}
