package com.rishitgoklani.hermes_front_mobile.domain.avatar.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred

/** Opens once; everything that must not draw an avatar before startup is reconciled waits on [await]. */
class StartupGate {
    private val done = CompletableDeferred<Unit>()
    val isOpen: Boolean get() = done.isCompleted
    fun open() { done.complete(Unit) }
    suspend fun await() { done.await() }
}

/**
 * Decorator: the carousel reads this switch first thing and draws nothing until it answers (`loaded`), so making it wait for the
 * [gate] keeps every avatar undrawn until the startup reconciliation is done, without blocking any thread.
 */
class GatedNativeGlSwitch(private val inner: NativeGlSwitch, private val gate: StartupGate) : NativeGlSwitch {
    override suspend fun disabled(): Boolean { gate.await(); return inner.disabled() }
    override suspend fun setDisabled(disabled: Boolean) = inner.setDisabled(disabled)
}

/**
 * Startup work that must finish before any avatar is drawn, run off the main thread: a model the app died on while it was still
 * PENDING becomes BROKEN ([ReconcilePending]), and when the avatar safety check turned the avatar off ([avatarOn] false) the face
 * falls back to the eyes. [gate] opens when this is done, also after a failure, so the face can never wait forever.
 * Returns the entries marked broken; never throws (a failure is passed to [onError]).
 */
class PrepareAvatarStartup(
    private val reconcile: ReconcilePending,
    private val active: ActiveSlotStore,
    val gate: StartupGate = StartupGate(),
    private val onError: (Exception) -> Unit = {},
) {
    suspend operator fun invoke(avatarOn: Boolean): List<AvatarEntry> {
        try {
            val broken = step { reconcile() } ?: emptyList()
            if (!avatarOn) step { active.set(AvatarSlot.Eyes) }   // independent of the reconcile step: the safety fallback must apply even if that failed
            return broken
        } finally {
            gate.open()
        }
    }

    private suspend fun <T> step(f: suspend () -> T): T? = try { f() } catch (e: CancellationException) { throw e } catch (e: Exception) { onError(e); null }
}
