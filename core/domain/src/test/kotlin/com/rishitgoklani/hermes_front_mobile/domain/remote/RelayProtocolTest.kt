package com.rishitgoklani.hermes_front_mobile.domain.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RelayProtocolTest {
    /** Shared with the Python relay tests: both sides must compute the same values. */
    private val fixture = Json.parseToJsonElement(File("../../hermes-plugins/fixtures/relay-protocol.json").readText()).jsonObject
    private fun f(k: String) = fixture[k]!!.jsonPrimitive.content
    private val token = f("token"); private val relayNonce = f("relayNonce"); private val phoneNonce = f("phoneNonce")

    @Test fun proofsMatchThePythonRelay() {
        assertEquals(f("phoneProofLink"), RelayProtocol.phoneProof(token, relayNonce, phoneNonce, RelayRole.Link))
        assertEquals(f("phoneProofProbe"), RelayProtocol.phoneProof(token, relayNonce, phoneNonce, RelayRole.Probe))
        assertEquals(f("relayProof"), RelayProtocol.relayProof(token, relayNonce, phoneNonce))
    }

    private fun challenge(v: Int = 1) = """{"type":"challenge","v":$v,"nonce":"$relayNonce"}"""

    @Test fun theHandshakeProvesTheTokenBothWaysWithoutSendingIt() {
        val h = RelayProtocol.Handshake(token, RelayRole.Link, phoneNonce)
        val sent = (h.receive(challenge()) as RelayProtocol.Handshake.Step.Send).frame
        assertFalse(token in sent); assertTrue(f("phoneProofLink") in sent); assertFalse(h.ready)
        assertEquals(RelayProtocol.Handshake.Step.Ready, h.receive("""{"type":"ready","proof":"${f("relayProof")}"}"""))
        assertTrue(h.ready)
    }

    @Test fun anEndThatDoesNotKnowTheTokenIsNotTrusted() {
        val h = RelayProtocol.Handshake(token, RelayRole.Link, phoneNonce).also { it.receive(challenge()) }
        val step = h.receive("""{"type":"ready","proof":"00"}""") as RelayProtocol.Handshake.Step.Fail
        assertEquals(LinkFailureKind.TokenMismatch, step.kind); assertFalse(h.ready)
    }

    @Test fun requestsBeforeSignInAndOddFramesFailTheHandshake() {
        listOf("""{"type":"request","id":1,"request":{}}""", """{"type":"ready","proof":"x"}""", "nonsense", """{"type":"challenge","v":1,"nonce":"short"}""", challenge(v = 2)).forEach {
            assertTrue(it, RelayProtocol.Handshake(token, RelayRole.Link, phoneNonce).receive(it) is RelayProtocol.Handshake.Step.Fail)
        }
    }

    @Test fun requestFramesCarryAnOrdinaryBridgeLine() {
        val r = RelayProtocol.request("""{"type":"request","id":7,"request":{"method":"list","token":"t"}}""")!!
        assertEquals(7L, r.id); assertEquals("list", RelayProtocol.methodOf(r.line))
        listOf("""{"type":"request","request":{}}""", """{"type":"request","id":1}""", """{"type":"other"}""", "x").forEach { assertNull(it, RelayProtocol.request(it)) }
    }

    @Test fun responsesAndCheckResultsRoundTrip() {
        assertEquals("""{"type":"response","id":3,"response":{"status":"completed"}}""", RelayProtocol.response(3, """{"status":"completed"}"""))
        assertEquals(RelayCheck(true, 12, null, false), RelayProtocol.checkResult("""{"type":"check_result","ok":true,"tools":12,"hermes_seen_seconds":null,"link_connected":false}"""))
        assertNull(RelayProtocol.checkResult("""{"type":"ready"}"""))
    }

    @Test fun aTargetNeedsAnAllowedAddressAndALongToken() {
        assertNull(RelayTarget("wss://relay.example.net", token, false).problem())
        assertNull(RelayTarget("ws://127.0.0.1:8644", token, false).problem())
        assertTrue(RelayTarget("ws://192.168.1.4:8644", token, false).problem() != null)
        assertNull(RelayTarget("ws://192.168.1.4:8644", token, true).problem())
        assertTrue("wss://" in RelayTarget("https://relay.example.net", token, false).problem()!!)
        assertTrue("token" in RelayTarget("wss://relay.example.net", "short", false).problem()!!)
        assertTrue(RelayTarget("", token, false).problem() != null)
        assertFalse(token in RelayTarget("wss://relay.example.net", token, false).toString())
    }
}
