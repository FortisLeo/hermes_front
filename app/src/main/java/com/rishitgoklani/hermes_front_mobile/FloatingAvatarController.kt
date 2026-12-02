package com.rishitgoklani.hermes_front_mobile

import com.rishitgoklani.hermes_front_mobile.domain.appstate.UiContext
import com.rishitgoklani.hermes_front_mobile.domain.avatar.floating.FloatingAvatarPolicy
import com.rishitgoklani.hermes_front_mobile.domain.avatar.floating.FloatingInputs
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.ActiveSlotStore
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarLibrary
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarStatus
import com.rishitgoklani.hermes_front_mobile.ui.avatar.FloatingAvatarWindow
import com.rishitgoklani.hermes_front_mobile.ui.avatar.ModelRequest
import com.rishitgoklani.hermes_front_mobile.ui.avatar.libraryModelUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Glue between the pure [FloatingAvatarPolicy] and the overlay window: collects what the policy needs and shows or hides
 * [window] (always on the main thread). A dismissal (long press) lasts until the app is opened again.
 */
class FloatingAvatarController(
    scope: CoroutineScope, private val window: () -> FloatingAvatarWindow, private val ui: UiContext,
    enabled: Flow<Boolean>, overlayAllowed: () -> Boolean, kill: Flow<Boolean>, safeMode: Flow<Boolean>,
    private val slots: ActiveSlotStore, private val library: AvatarLibrary, private val modelExists: (String) -> Boolean,
) {
    private val dismissed = MutableStateFlow(false)
    private var floating: FloatingAvatarWindow? = null

    init {
        scope.launch(Dispatchers.Main.immediate) { ui.visible.collect { if (it) dismissed.value = false } }
        scope.launch(Dispatchers.Main.immediate) {
            val core = combine(enabled, ui.visible, ui.pip, kill, safeMode) { e, v, pip, k, s -> arrayOf(e, v, pip, k, s) }
            combine(core, slots.slot(), library.entries(), dismissed) { c, slot, entries, d ->
                val model = (slot as? AvatarSlot.Model)?.let { m -> entries.firstOrNull { it.id == m.id && it.status != AvatarStatus.BROKEN && modelExists(it.id) } }
                FloatingInputs(c[0], overlayAllowed(), appVisible = c[1], inPip = c[2], killActive = c[3], safeMode = c[4], hasAvatar = model != null, dismissedUntilOpen = d) to model?.let { ModelRequest(it.id, libraryModelUrl(it.id), it.textureCap) }
            }.collect { (inputs, model) ->
                if (FloatingAvatarPolicy.shouldShow(inputs) && model != null) { (floating ?: window().also { floating = it }).let { w -> runCatching { w.show(model) }.onFailure { floating = null } } }
                else { floating?.hide(); floating = null }
                ui.setFloating(floating?.isShowing == true)
            }
        }
    }

    /** Long press on the bubble: hide it until the app is next opened. */
    fun dismiss() { dismissed.value = true }
}
