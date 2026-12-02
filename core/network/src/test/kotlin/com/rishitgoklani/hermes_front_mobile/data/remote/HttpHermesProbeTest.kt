package com.rishitgoklani.hermes_front_mobile.data.remote

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.remote.HermesProbeResult
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpHermesProbeTest {
    private val server = MockWebServer().also { it.start() }
    @After fun tearDown() { runCatching { server.shutdown() } }
    private fun config() = HermesConfig(baseUrl = server.url("/").toString(), apiKey = "k")
    private fun probe(c: HermesConfig = config()) = runBlocking { HttpHermesProbe().probe(c) }
    private fun reason(r: HermesProbeResult) = (r as HermesProbeResult.Failed).reason

    @Test fun readsTheVersionAndSendsTheKeyOnlyWhereItIsNeeded() {
        server.enqueue(MockResponse().setBody("""{"status":"ok","version": "0.23"}""")); server.enqueue(MockResponse().setBody("{}"))
        assertEquals(HermesProbeResult.Ok("0.23"), probe())
        assertNull(server.takeRequest().getHeader("Authorization"))
        server.takeRequest().let { assertEquals("/v1/models", it.path); assertEquals("Bearer k", it.getHeader("Authorization")) }
    }

    @Test fun explainsARejectedKey() {
        server.enqueue(MockResponse().setBody("{}")); server.enqueue(MockResponse().setResponseCode(401))
        assertTrue("API key" in reason(probe()))
    }

    @Test fun explainsAWrongServerAndARedirect() {
        server.enqueue(MockResponse().setResponseCode(404)); assertTrue("404" in reason(probe()))
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "https://example.com")); assertTrue("redirects" in reason(probe()))
    }

    @Test fun explainsAForbiddenAddressAndNobodyListening() {
        assertTrue("https://" in reason(probe(HermesConfig(baseUrl = "http://hermes.example.com", apiKey = "k"))))
        val c = config(); server.shutdown()
        assertTrue("running" in reason(probe(c)))
    }
}
