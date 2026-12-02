package com.rishitgoklani.hermes_front_mobile.domain.voice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Port: the system's audio focus. [request] asks for a short claim that lets music duck under the bot's voice; false means it was refused (a call is on). */
interface AudioFocusPort {
    /** [onLost] runs when another app or a call takes the focus away. */
    fun request(onLost: () -> Unit): Boolean
    fun abandon()
}

/**
 * Holds audio focus exactly while the bot is speaking, so music ducks and a call is not talked over.
 * When focus is refused or taken away the bot stops mid-sentence ([onLost]): a short spoken answer is not worth resuming.
 */
class SpeechFocus(private val focus: AudioFocusPort, private val onLost: () -> Unit) {
    private var held = false

    fun onSpeaking(speaking: Boolean) {
        if (speaking && !held) {
            held = focus.request { if (held) { held = false; focus.abandon(); onLost() } }
            if (!held) onLost()
        } else if (!speaking && held) { held = false; focus.abandon() }
    }

    /** Follows [speaking] (the live voice or the TTS voice sounding) until the scope ends. */
    fun bind(scope: CoroutineScope, speaking: Flow<Boolean>): Job = scope.launch { speaking.distinctUntilChanged().collect(::onSpeaking) }
}
