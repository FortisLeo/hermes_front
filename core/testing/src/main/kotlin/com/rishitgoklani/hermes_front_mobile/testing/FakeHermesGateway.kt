package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.HermesGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Shared fake: emits the scripted deltas, or throws [failure] if set. Records sent prompts.
 * With [hold], the reply pauses after the deltas until it is completed (to test stopping a reply mid-stream).
 */
class FakeHermesGateway(
    private val deltas: List<String> = emptyList(),
    private val failure: Throwable? = null,
    private val hold: CompletableDeferred<Unit>? = null,
) : HermesGateway {
    val sent = mutableListOf<String>()
    override fun send(text: String, imageJpegBase64: String?): Flow<String> = flow {
        sent += text
        deltas.forEach { emit(it) }
        hold?.await()
        failure?.let { throw it }
    }
}

/** Shared fake for delegated tasks: [script] decides the reply for each (session, prompt); records every call. */
class FakeHermesTaskGateway(private val script: (String, String) -> kotlinx.coroutines.flow.Flow<String> = { _, _ -> flow { emit("Done.") } }) : com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTaskGateway {
    val calls = mutableListOf<Pair<String, String>>()
    override fun run(sessionId: String, prompt: String): Flow<String> { calls += sessionId to prompt; return script(sessionId, prompt) }
}
