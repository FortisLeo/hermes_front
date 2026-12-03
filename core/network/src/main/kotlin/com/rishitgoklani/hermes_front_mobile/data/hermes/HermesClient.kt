package com.rishitgoklani.hermes_front_mobile.data.hermes

import com.rishitgoklani.hermes_front_mobile.data.remote.SecureRoute
import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.HermesGateway
import com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTaskGateway
import com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiLog
import com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiSource
import com.rishitgoklani.hermes_front_mobile.domain.diagnostics.ApiStatus
import com.rishitgoklani.hermes_front_mobile.domain.remote.ConnectionProblems
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class HermesClient(
    private val config: () -> HermesConfig,
    /** Extra context sent as a system message with every request (e.g. the local date and time). Empty = none. */
    private val context: () -> String = { "" },
    private val http: OkHttpClient = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // streaming: no read timeout
        .build(),
    /** Where requests and streamed replies are recorded for the Debug screen. */
    private val log: ApiLog? = null,
) : HermesGateway, HermesTaskGateway {

    override fun send(text: String, imageJpegBase64: String?): Flow<String> = stream(text, imageJpegBase64, whole = false) { config() }
    /** A delegated task: its own Hermes session so follow-ups (the user's answers) keep the context. */
    override fun run(sessionId: String, prompt: String): Flow<String> = stream(prompt, null, whole = true) { config().copy(sessionId = sessionId) }

    /**
     * [whole]: a delegated task's outcome, so a stream that is cut off or ends with the agent failing is an error, never a short success.
     * Cancelling the collector closes the connection at once, even while Hermes is silent, which is also what tells Hermes to stop.
     */
    private fun stream(text: String, imageJpegBase64: String?, whole: Boolean, configFor: () -> HermesConfig): Flow<String> = channelFlow {
        val cfg = configFor()
        val body = buildBody(text, imageJpegBase64, cfg)
        val entry = log?.begin(ApiSource.Hermes, "POST /v1/chat/completions", body.toString())
        var closed = false
        fun close(status: ApiStatus, response: String? = null) { if (!closed) { closed = true; entry?.let { log?.finish(it, status, response) } } }
        val request = Request.Builder()
            .url(cfg.baseUrl.trimEnd('/') + "/v1/chat/completions")
            .header("Authorization", "Bearer ${cfg.apiKey}")
            .header("X-Hermes-Session-Id", cfg.sessionId)
            .post(body.toString().toRequestBody(JSON))
            .build()
        try {
        // Refuses cleartext to anything the transport rules do not allow, before the key leaves the app.
        val route = SecureRoute.prepare(http, request, cfg.allowPrivateCleartext)
        val call = route.client.newCall(route.request)
        // The read below blocks a thread, so cancellation has to close the socket from another one.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { call.cancel() } }
        try {
        call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("Hermes HTTP ${response.code}" + if (response.code == 401 || response.code == 403) ": the API key was rejected" else "")
            val source = response.body!!.source()
            var received = false
            var ended = false
            while (true) {
                val line = source.readUtf8Line() ?: break
                when (val event = SseParser.parseLine(line)) {
                    is SseParser.Event.Delta -> { received = true; entry?.let { log?.append(it, event.text) }; send(event.text) }
                    SseParser.Event.Done -> { ended = true; break }
                    is SseParser.Event.Finish -> {
                        ended = true
                        if (event.reason != "stop" && (whole || !received)) throw IOException(event.error ?: "Hermes stopped before finishing (${event.reason})")
                    }
                    null -> Unit
                }
            }
            if (whole && !ended) throw IOException("the connection to Hermes dropped before it finished")
        }
        } finally { closer.cancel() }
        close(ApiStatus.Ok)
        } catch (e: kotlinx.coroutines.CancellationException) { close(ApiStatus.Error, "cancelled"); throw e }
        catch (e: Exception) {
            if (!isActive) { close(ApiStatus.Error, "cancelled"); ensureActive() }   // the socket was closed because we were cancelled
            close(ApiStatus.Error, e.message ?: e::class.simpleName.orEmpty()); throw speakable(e)
        }
    }.buffer(kotlinx.coroutines.channels.Channel.UNLIMITED).flowOn(Dispatchers.IO)

    /** Not reaching Hermes at all is reported in words the voice can say; other failures pass through. */
    private fun speakable(e: Exception): Exception = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.NoRouteToHostException, is java.net.SocketTimeoutException, is javax.net.ssl.SSLException ->
            IOException(ConnectionProblems.explain(e, "Hermes"), e)
        else -> e
    }

    internal fun buildBody(text: String, imageB64: String?, cfg: HermesConfig): JsonObject {
        val content = if (imageB64 == null) JsonPrimitive(text) else JsonArray(listOf(
            JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive(text))),
            JsonObject(mapOf(
                "type" to JsonPrimitive("image_url"),
                "image_url" to JsonObject(mapOf("url" to JsonPrimitive("data:image/jpeg;base64,$imageB64"))),
            )),
        ))
        return JsonObject(mapOf(
            "model" to JsonPrimitive("hermes-agent"),
            "stream" to JsonPrimitive(true),
            "user" to JsonPrimitive(cfg.sessionId),
            "messages" to JsonArray(listOfNotNull(
                context().takeIf { it.isNotBlank() }?.let { JsonObject(mapOf("role" to JsonPrimitive("system"), "content" to JsonPrimitive(it))) },
                JsonObject(mapOf("role" to JsonPrimitive("user"), "content" to content)),
            )),
        ))
    }

    private companion object { val JSON = "application/json".toMediaType() }
}
