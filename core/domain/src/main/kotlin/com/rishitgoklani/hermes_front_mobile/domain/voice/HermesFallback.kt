package com.rishitgoklani.hermes_front_mobile.domain.voice

import com.rishitgoklani.hermes_front_mobile.domain.live.LiveFailure
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveFailureKind

/**
 * When Gemini Live fails, the conversation goes to the Hermes voice loop instead of ending in silence, and later wake-ups go
 * straight there until the cause has had time to pass. [reset] (the user changed the Gemini settings) tries Gemini again at once.
 */
class HermesFallback(
    private val available: suspend () -> Boolean,
    private val announce: suspend (String) -> Unit,
    /** One Hermes voice turn, from listening to the spoken reply. */
    private val turn: suspend () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var until = 0L

    val active: Boolean get() = clock() < until

    fun reset() { until = 0L }

    /** Handles a failed Live conversation. False when Hermes cannot take over, so the caller should retry Live as before. */
    suspend fun takeOver(failure: Throwable): Boolean {
        if (!available()) return false
        val kind = LiveFailure.classify(failure.message).kind
        until = clock() + cooldownMs(kind)
        announce("Gemini isn't available, so I'm using Hermes. Go ahead.")
        turn()
        return true
    }

    suspend fun converse() = turn()

    private fun cooldownMs(kind: LiveFailureKind) = when (kind) {
        LiveFailureKind.Auth, LiveFailureKind.Model -> 10 * 60_000L
        LiveFailureKind.Quota -> 5 * 60_000L
        LiveFailureKind.Network, LiveFailureKind.Other -> 30_000L
    }
}
