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

/** Shared fake of [com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskNews]: [emit] publishes a news item that stays pending until someone claims it. */
class FakeTaskNews : com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskNews {
    private val flow = kotlinx.coroutines.flow.MutableSharedFlow<com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent>(extraBufferCapacity = 16)
    override val events: Flow<com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent> = flow
    val untold = mutableListOf<com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent>()
    val told = mutableListOf<com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent>()
    var userSpoke = 0
    fun emit(e: com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent) {
        if (e !is com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent.Progress) untold += e
        flow.tryEmit(e)
    }
    override fun pending() = untold.toList()
    override fun heard(event: com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskEvent): Boolean = untold.remove(event).also { if (it) told += event }
    override fun userSpoke() { userSpoke++ }
}
