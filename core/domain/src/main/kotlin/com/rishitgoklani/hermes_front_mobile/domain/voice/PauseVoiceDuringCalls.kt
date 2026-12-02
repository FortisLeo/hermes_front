package com.rishitgoklani.hermes_front_mobile.domain.voice

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * A phone call (or another app's voice call) owns the microphone and speaker: the always-listening loop and any live conversation stop for its duration
 * and come back by themselves afterwards, but only if they were on before and nothing (kill switch, safe mode) forbids it now.
 * Stopping the loop cancels a running conversation, which closes its connection and releases the microphone. The saved on/off preference is not touched.
 */
class PauseVoiceDuringCalls(private val inCall: Flow<Boolean>, private val wake: WakeController, private val canResume: () -> Boolean = { true }) {
    private var pausedByCall = false

    suspend fun run() = inCall.distinctUntilChanged().collect { call ->
        if (call) {
            if (wake.enabled.value) { pausedByCall = true; wake.stop(save = false) }
        } else if (pausedByCall) {
            pausedByCall = false
            if (canResume()) wake.start(save = false)
        }
    }
}
