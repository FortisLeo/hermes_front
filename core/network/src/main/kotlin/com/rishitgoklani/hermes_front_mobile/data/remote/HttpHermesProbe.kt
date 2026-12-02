package com.rishitgoklani.hermes_front_mobile.data.remote

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.remote.ConnectionProblems
import com.rishitgoklani.hermes_front_mobile.domain.remote.HermesProbe
import com.rishitgoklani.hermes_front_mobile.domain.remote.HermesProbeResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** `/health` says whether it is Hermes at all; `/v1/models` with the key says whether the key is accepted. */
class HttpHermesProbe(private val http: OkHttpClient = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build()) : HermesProbe {

    override suspend fun probe(config: HermesConfig): HermesProbeResult = withContext(Dispatchers.IO) {
        try {
            val (healthCode, health) = get(config, "/health", withKey = false)
            if (healthCode !in 200..299) return@withContext HermesProbeResult.Failed(unexpected(healthCode))
            val (code, _) = get(config, "/v1/models", withKey = true)
            when (code) {
                in 200..299 -> HermesProbeResult.Ok(VERSION.find(health)?.groupValues?.get(1).orEmpty())
                401, 403 -> HermesProbeResult.Failed("Hermes rejected the API key.")
                else -> HermesProbeResult.Failed(unexpected(code))
            }
        } catch (e: CancellationException) { throw e }
        catch (e: IllegalArgumentException) { HermesProbeResult.Failed("That Hermes address is not valid.") }
        catch (e: Exception) { HermesProbeResult.Failed(ConnectionProblems.explain(e, "Hermes")) }
    }

    private fun unexpected(code: Int) =
        if (code in 300..399) "The server redirects elsewhere (HTTP $code). Enter the final address of the Hermes API server."
        else "The server answered HTTP $code. Check that the address is the Hermes API server (usually port 8642)."

    private fun get(config: HermesConfig, path: String, withKey: Boolean): Pair<Int, String> {
        val request = Request.Builder().url(config.baseUrl.trim().trimEnd('/') + path)
            .apply { if (withKey) header("Authorization", "Bearer ${config.apiKey}") }.build()
        val route = SecureRoute.prepare(http, request, config.allowPrivateCleartext)
        return route.client.newCall(route.request).execute().use { it.code to it.peekBody(4096).string() }
    }

    private companion object { val VERSION = Regex(""""version":\s*"([^"]+)"""") }
}
