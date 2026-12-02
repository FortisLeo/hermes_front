package com.rishitgoklani.hermes_front_mobile.data.live

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTextModelTest {
    private val server = MockWebServer().apply { start() }
    @After fun tearDown() = server.shutdown()
    private fun model(key: String = "test-key") = GeminiTextModel({ key }, "m", server.url("/v1beta").toString())

    @Test fun sendsTheKeyInAHeaderAndNoTools() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":"SUMMARY: ok"}]}}]}"""))
        assertEquals("SUMMARY: ok", model().complete("hi"))
        val sent = server.takeRequest()
        assertEquals("test-key", sent.getHeader("x-goog-api-key")); assertFalse(sent.path!!.contains("test-key"))
        assertFalse(sent.body.readUtf8().contains("tools"))
    }

    @Test fun quotaIsExplainedWithoutTheKey() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429))
        val error = runCatching { model().complete("hi") }.exceptionOrNull()!!.message!!
        assertTrue(error.contains("quota")); assertFalse(error.contains("test-key"))
    }
}
