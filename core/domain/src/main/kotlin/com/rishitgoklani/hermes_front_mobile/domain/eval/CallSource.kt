package com.rishitgoklani.hermes_front_mobile.domain.eval

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Who asked for a tool call: Hermes over the bridge ([BRIDGE]), the Gemini Live conversation ([LIVE]) or the app itself ([APP]: routines,
 * the face screen, behaviours). The caller puts it in the coroutine context; decorators read it with [current].
 */
class CallSource(val name: String) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CallSource> {
        const val BRIDGE = "bridge"
        const val LIVE = "live"
        const val APP = "app"

        /** The source of the call running in this coroutine; [APP] when nobody said. */
        suspend fun current(): String = coroutineContext[Key]?.name ?: APP
    }
}
