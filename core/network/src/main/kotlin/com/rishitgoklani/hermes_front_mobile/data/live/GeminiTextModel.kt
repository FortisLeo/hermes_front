package com.rishitgoklani.hermes_front_mobile.data.live

import com.rishitgoklani.hermes_front_mobile.domain.meeting.TextModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A plain Gemini text call with no tools declared. The key goes in a header, never in the URL, and never into an error message. */
class GeminiTextModel(
    private val apiKey: suspend () -> String,
    private val model: String = DEFAULT_MODEL,
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS).build(),
) : TextModel {
    override suspend fun complete(prompt: String): String = withContext(Dispatchers.IO) {
        val key = apiKey().trim()
        if (key.isEmpty()) throw IOException("add a Gemini API key in Settings to get summaries")
        val body = buildJsonObject { putJsonArray("contents") { addJsonObject { putJsonArray("parts") { addJsonObject { put("text", prompt) } } } } }
        val request = Request.Builder().url("$baseUrl/models/$model:generateContent").header("x-goog-api-key", key).post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException(if (r.code == 429) "the Gemini quota is used up" else "Gemini answered ${r.code}")
            val root = Json.parseToJsonElement(r.body?.string().orEmpty()) as? JsonObject
            val parts = ((((root?.get("candidates") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("content") as? JsonObject)?.get("parts") as? JsonArray).orEmpty()
            parts.mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull }.joinToString("").ifBlank { throw IOException("Gemini sent no text") }
        }
    }

    companion object { const val DEFAULT_MODEL = "gemini-3.5-flash-lite" }
}
