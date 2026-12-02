package com.rishitgoklani.hermes_front_mobile.domain.live

import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarEntry
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot

/** Short sentences telling the live model what the app is showing, so it never talks about a face it is not wearing. */
object LiveAppState {
    fun face(slot: AvatarSlot, installed: List<AvatarEntry>): String = when (slot) {
        AvatarSlot.Eyes -> "Your face is the simple animated eyes (not a 3D avatar)."
        is AvatarSlot.Model -> {
            val name = installed.firstOrNull { it.id == slot.id }?.name
            "Your face is now a 3D avatar${name?.let { " called $it" }.orEmpty()}, a full character body with expressions (not the eyes)."
        }
    }
}
