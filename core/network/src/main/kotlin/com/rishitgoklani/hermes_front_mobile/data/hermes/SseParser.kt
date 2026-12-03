package com.rishitgoklani.hermes_front_mobile.data.hermes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Parses OpenAI-style chat-completion SSE lines into content deltas. */
object SseParser {
    private val json = Json { ignoreUnknownKeys = true }

    sealed interface Event {
        data class Delta(val text: String) : Event
        data object Done : Event
        /** The final chunk's reason; anything but "stop" means the agent failed or stopped early, with [error] saying why when Hermes does. */
        data class Finish(val reason: String, val error: String?) : Event
    }

    /** Returns null for lines that carry no content (comments, blank, role-only chunks). */
    fun parseLine(line: String): Event? {
        if (!line.startsWith("data:")) return null
        val payload = line.removePrefix("data:").trim()
        if (payload.isEmpty()) return null
        if (payload == "[DONE]") return Event.Done
        val obj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return null
        val content = obj.firstDeltaContent()
        if (!content.isNullOrEmpty()) return Event.Delta(content)
        return obj.finish()
    }

    private fun JsonObject.finish(): Event.Finish? = runCatching {
        val reason = this["choices"]!!.jsonArray[0].jsonObject["finish_reason"]?.jsonPrimitive?.contentOrNull ?: return null
        Event.Finish(reason, (this["error"] as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull)
    }.getOrNull()

    private fun JsonObject.firstDeltaContent(): String? = runCatching {
        this["choices"]!!.jsonArray[0].jsonObject["delta"]!!.jsonObject["content"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()
}
