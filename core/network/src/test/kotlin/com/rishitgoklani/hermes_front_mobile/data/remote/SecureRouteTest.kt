package com.rishitgoklani.hermes_front_mobile.data.remote

import com.rishitgoklani.hermes_front_mobile.data.hermes.HermesClient
import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportRefused
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class SecureRouteTest {
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    @After fun tearDown() = server.shutdown()
    private fun request(url: String) = Request.Builder().url(url).header("Authorization", "Bearer k").build()
    private val base = OkHttpClient()

    @Test fun cleartextToAPublicHostIsRefusedBeforeAnythingIsSent() {
        assertThrows(TransportRefused::class.java) { SecureRoute.prepare(base, request("http://hermes.example.com/"), true) }
        assertThrows(TransportRefused::class.java) { SecureRoute.prepare(base, request("http://192.168.1.5:8642/"), false) }
    }

    @Test fun tlsRequestsAreUnchangedButNeverFollowRedirects() {
        val p = SecureRoute.prepare(base, request("https://hermes.example.com/"), false)
        assertEquals("hermes.example.com", p.request.url.host); assertFalse(p.client.followRedirects); assertFalse(p.client.followSslRedirects)
    }

    @Test fun anApprovedPrivateAddressIsDialledThroughTheLoopbackNameWithItsRealHost() {
        // The "private" address is pointed at the local test server.
        val p = SecureRoute.prepare(base, request("http://192.168.1.5:${server.port}/v1"), true) { InetAddress.getByName("127.0.0.1") }
        assertEquals("localhost", p.request.url.host)
        server.enqueue(MockResponse().setBody("ok"))
        assertEquals("ok", p.client.newCall(p.request).execute().use { it.body!!.string() })
        val seen = server.takeRequest()
        assertEquals("192.168.1.5:${server.port}", seen.getHeader("Host")); assertEquals("/v1", seen.path)
    }

    @Test fun theLiteralAddressIsTheOneResolved() {
        val p = SecureRoute.prepare(base, request("http://10.1.2.3:8642/"), true)
        assertEquals("10.1.2.3", p.client.dns.lookup("localhost").single().hostAddress)
    }

    @Test fun aRedirectIsNotFollowedSoTheKeyStaysWithTheConfiguredServer() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://example.com/steal"))
        val client = HermesClient({ HermesConfig(baseUrl = server.url("/").toString(), apiKey = "k") })
        val failure = runCatching { client.send("hi").toList() }.exceptionOrNull()
        assertTrue(failure!!.message!!, "302" in failure.message!!); assertEquals(1, server.requestCount)
    }

    @Test fun hermesNotBeingThereIsReportedInWordsThatCanBeSpoken() {
        val url = server.url("/").toString(); server.shutdown()
        val failure = runCatching { runBlocking { HermesClient({ HermesConfig(baseUrl = url, apiKey = "k") }).send("hi").toList() } }.exceptionOrNull()
        assertTrue(failure!!.message!!, "Nothing accepted the connection for Hermes" in failure.message!!)
    }

    @Test fun theChatClientRefusesAForbiddenAddress() {
        val client = HermesClient({ HermesConfig(baseUrl = "http://hermes.example.com:8642", apiKey = "k") })
        assertThrows(TransportRefused::class.java) { runBlocking { client.send("hi").toList() } }
    }
}
