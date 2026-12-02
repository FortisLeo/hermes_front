package com.rishitgoklani.hermes_front_mobile.domain.live

/** Why a Live connection failed, in terms the user can act on. */
enum class LiveFailureKind(val retryable: Boolean) {
    /** Wrong, revoked or unauthorised key (HTTP 401/403, "API key not valid"). Retrying cannot help. */
    Auth(false),
    /** Rate limit or exhausted quota (HTTP 429, "RESOURCE_EXHAUSTED"). Retrying immediately makes it worse. */
    Quota(false),
    /** The model name is not served (HTTP 404, "model not found"). */
    Model(false),
    /** No route to the server, DNS, timeout, dropped socket. Worth retrying. */
    Network(true),
    Other(true),
}

/** Reads the text of a close frame or an HTTP/IO error (already free of the key) and says what went wrong. Pure. */
object LiveFailure {
    data class Result(val kind: LiveFailureKind, val notice: String)

    fun classify(reason: String?): Result {
        val r = reason.orEmpty().lowercase()
        fun has(vararg w: String) = w.any { it in r }
        return when {
            has("http 401", "http 403", "api key", "api_key", "permission_denied", "permission denied", "unauthenticated", "not authorized") ->
                Result(LiveFailureKind.Auth, "Gemini rejected the API key. Check it in Settings > Gemini Live voice.")
            has("http 429", "resource_exhausted", "quota", "rate limit", "too many requests") ->
                Result(LiveFailureKind.Quota, "Gemini says the quota or rate limit is used up. Try again later, or switch to Hermes voice.")
            has("http 404", "not found", "not supported", "unknown model", "is not found for api") ->
                Result(LiveFailureKind.Model, "Gemini does not offer that model. Check the model name in Settings.")
            has("unable to resolve", "unknownhost", "failed to connect", "timeout", "timed out", "did not answer", "network", "connection reset", "connection abort", "broken pipe", "unreachable", "eof") ->
                Result(LiveFailureKind.Network, "No connection to Gemini. Check the network.")
            else -> Result(LiveFailureKind.Other, "Stopped: " + (reason?.takeIf { it.isNotBlank() } ?: "connection problem"))
        }
    }
}
