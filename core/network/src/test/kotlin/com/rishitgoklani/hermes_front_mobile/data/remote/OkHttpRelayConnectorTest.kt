package com.rishitgoklani.hermes_front_mobile.data.remote

import com.rishitgoklani.hermes_front_mobile.data.bridge.BridgeProtocol
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkFailure
import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkFailureKind
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayCheck
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayProtocol
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayRole
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The phone's relay connection against a scripted relay, serving through the real bridge protocol. */
class OkHttpRelayConnectorTest {
    private val token = "k".repeat(40)
    private val server = MockWebServer().also { it.start() }
    private val received = LinkedBlockingQueue<JsonObject>()
    private var killed = false
    private var ran = 0
    private val protocol = BridgeProtocol(CapabilityRegistry(listOf(Capability("battery", "Battery.") { ran++; ActionResult.completed("85 percent") })), { killed }) { token }
    private val connector = OkHttpRelayConnector(handshakeTimeoutMs = 3_000, checkTimeoutMs = 3_000)
    @After fun tearDown() { runCatching { server.shutdown() } }

    private fun target() = RelayTarget("ws://127.0.0.1:${server.port}/relay", token, false)
    private fun next(): JsonObject = received.poll(5, TimeUnit.SECONDS) ?: error("nothing from the phone")
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    /** A relay that signs in like the Python one (with [relayToken]) and then runs [afterReady]. */
    private fun relay(relayToken: String = token, afterReady: (WebSocket, RelayRole) -> Unit) {
        val nonce = "n".repeat(32)
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            var ready = false
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send("""{"type":"challenge","v":1,"nonce":"$nonce"}""") }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val m = RelayProtocol.parse(text)!!
                received.put(m)
                if (!ready) {
                    val role = RelayRole.entries.first { it.wire == m.s("role") }
                    if (m.s("proof") != RelayProtocol.phoneProof(relayToken, nonce, m.s("nonce"), role)) { webSocket.close(4401, "unauthorized"); return }
                    ready = true
                    webSocket.send("""{"type":"ready","proof":"${RelayProtocol.relayProof(relayToken, nonce, m.s("nonce"))}"}""")
                    afterReady(webSocket, role)
                }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        }))
    }

    private fun WebSocket.ask(id: Int, request: String) { send("""{"type":"request","id":$id,"request":$request}""") }

    @Test fun servesTheBridgeProtocolWithTheSameTokenCheckAndKillSwitch() = runBlocking {
        var socket: WebSocket? = null
        relay { ws, _ -> socket = ws; ws.ask(1, """{"method":"call","name":"battery","token":"$token"}""") }
        var ready = false
        val serving = async(Dispatchers.IO) { runCatching { connector.serve(target(), { ready = true }, protocol::handle) }.exceptionOrNull() }
        val auth = next(); assertEquals("auth", auth.s("type")); assertFalse(token in auth.toString())
        assertEquals("85 percent", next()["response"]!!.jsonObject.s("message")); assertTrue(ready)

        socket!!.ask(2, """{"method":"call","name":"battery","token":"wrong"}""")
        assertEquals("denied", next()["response"]!!.jsonObject.s("status"))
        killed = true
        socket!!.ask(3, """{"method":"call","name":"battery","token":"$token"}""")
        assertTrue("Kill switch" in next()["response"]!!.jsonObject.s("message")); assertEquals(1, ran)

        socket!!.close(1001, "bye")
        val failure = withTimeout(5_000) { serving.await() } as LinkFailure
        assertEquals(LinkFailureKind.Network, failure.kind)
    }

    @Test fun aRelayWithAnotherTokenGetsNoToolsAndTheFailureSaysSo() = runBlocking {
        relay(relayToken = "z".repeat(40)) { _, _ -> error("must not sign in") }
        val failure = runCatching { connector.serve(target(), {}, protocol::handle) }.exceptionOrNull() as LinkFailure
        assertEquals(LinkFailureKind.TokenMismatch, failure.kind); assertFalse(token in failure.message!!)
    }

    @Test fun requestsSentBeforeTheRelayProvesItselfAreNeverRun() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.ask(1, """{"method":"call","name":"battery","token":"$token"}""") }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        }))
        val failure = runCatching { connector.serve(target(), {}, protocol::handle) }.exceptionOrNull() as LinkFailure
        assertEquals(LinkFailureKind.Protocol, failure.kind); assertEquals(0, ran)
    }

    @Test fun theCheckAnswersOnlyTheToolListAndReturnsWhatTheRelayFound() = runBlocking {
        relay { ws, role ->
            assertEquals(RelayRole.Probe, role)
            ws.ask(1, """{"method":"call","name":"battery","token":"$token"}""")
            ws.ask(2, """{"method":"list","token":"$token"}""")
        }
        val checking = async(Dispatchers.IO) { connector.check(target(), protocol::handle) }
        next() // auth
        val frames = listOf(next(), next())
        assertTrue(frames.any { it.s("type") == "check" })
        assertEquals("2", frames.first { it.s("type") == "response" }.s("id"))
        assertEquals(0, ran)
        checking.cancel()
    }

    @Test fun theCheckResultIsParsed() = runBlocking {
        relay { ws, _ -> ws.send("""{"type":"check_result","ok":true,"tools":1,"hermes_seen_seconds":4,"link_connected":true}""") }
        assertEquals(RelayCheck(true, 1, 4, true), connector.check(target(), protocol::handle))
    }

    @Test fun aServerThatIsNotARelayIsExplained() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        val failure = runCatching { connector.serve(target(), {}, protocol::handle) }.exceptionOrNull() as LinkFailure
        assertEquals(LinkFailureKind.Protocol, failure.kind); assertTrue("404" in failure.message!!)
    }

    @Test fun aForbiddenAddressIsNeverDialled() = runBlocking {
        val failure = runCatching { connector.serve(RelayTarget("ws://relay.example.net", token, true), {}, protocol::handle) }.exceptionOrNull() as LinkFailure
        assertEquals(LinkFailureKind.Refused, failure.kind); assertEquals(0, server.requestCount)
    }

    @Test fun nobodyListeningIsANetworkFailure() = runBlocking {
        val t = target(); server.shutdown()
        val failure = runCatching { connector.serve(t, {}, protocol::handle) }.exceptionOrNull() as LinkFailure
        assertEquals(LinkFailureKind.Network, failure.kind); assertTrue("running" in failure.message!!)
    }
}
