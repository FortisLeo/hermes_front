package com.rishitgoklani.hermes_front_mobile.domain.remote

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** A phone either carries tool calls ([Link]) or only tests the way there and back ([Probe]), which never replaces the live link. */
enum class RelayRole(val wire: String) { Link("link"), Probe("probe") }

/** What the relay found when asked to try the path back to the phone. */
data class RelayCheck(val phoneAnswered: Boolean, val tools: Int, val hermesSeenSecondsAgo: Long?, val linkConnected: Boolean)

/**
 * Wire format between the phone and the relay (JSON text frames over a WebSocket). Both ends prove they know the bridge token without
 * sending it: the relay challenges, the phone answers first, then the relay answers. Only after that are tool requests accepted.
 *
 *   relay -> {"type":"challenge","v":1,"nonce":R}
 *   phone -> {"type":"auth","role":"link|probe","nonce":P,"proof":HMAC(token,"deskbot-relay-v1|phone|R|P|role")}
 *   relay -> {"type":"ready","proof":HMAC(token,"deskbot-relay-v1|relay|P|R")}
 *   relay -> {"type":"request","id":1,"request":{"method":"list|call",...,"token":T}}     (the ordinary bridge request)
 *   phone -> {"type":"response","id":1,"response":{...}}                                  (the ordinary bridge response)
 *   phone -> {"type":"check"}            relay -> {"type":"check_result","ok":true,"tools":N,"hermes_seen_seconds":S|null,"link_connected":true}
 */
object RelayProtocol {
    const val VERSION = 1
    /** A token short enough to guess is not accepted for a connection that leaves the phone. */
    const val MIN_TOKEN = 24
    /** Same limit as one line of the local bridge. */
    const val MAX_FRAME = 256 * 1024
    private const val DOMAIN = "deskbot-relay-v1"
    private val json = Json { ignoreUnknownKeys = true }

    fun phoneProof(token: String, relayNonce: String, phoneNonce: String, role: RelayRole) = hmac(token, "$DOMAIN|phone|$relayNonce|$phoneNonce|${role.wire}")
    fun relayProof(token: String, relayNonce: String, phoneNonce: String) = hmac(token, "$DOMAIN|relay|$phoneNonce|$relayNonce")

    private fun hmac(key: String, message: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
        return mac.doFinal(message.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun parse(frame: String): JsonObject? = runCatching { json.parseToJsonElement(frame) as? JsonObject }.getOrNull()
    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    data class Request(val id: Long, val line: String)

    /** The bridge request inside a `request` frame, as the one line the bridge protocol reads; null for anything else. */
    fun request(frame: String): Request? {
        val o = parse(frame) ?: return null
        if (o.text("type") != "request") return null
        val id = (o["id"] as? JsonPrimitive)?.longOrNull ?: return null
        val body = o["request"] as? JsonObject ?: return null
        return Request(id, body.toString())
    }

    fun methodOf(line: String): String? = parse(line)?.text("method")

    fun response(id: Long, bridgeResponse: String): String = buildJsonObject {
        put("type", "response"); put("id", id); put("response", parse(bridgeResponse) ?: JsonObject(emptyMap()))
    }.toString()

    val checkFrame: String = """{"type":"check"}"""

    fun checkResult(frame: String): RelayCheck? {
        val o = parse(frame)?.takeIf { it.text("type") == "check_result" } ?: return null
        return RelayCheck(
            (o["ok"] as? JsonPrimitive)?.booleanOrNull == true,
            (o["tools"] as? JsonPrimitive)?.intOrNull ?: 0,
            (o["hermes_seen_seconds"] as? JsonPrimitive)?.longOrNull,
            (o["link_connected"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

    /** The phone's half of the handshake, free of any transport. [nonce] must be fresh and random for every connection. */
    class Handshake(private val token: String, private val role: RelayRole, private val nonce: String) {
        private var relayNonce: String? = null
        var ready = false
            private set

        sealed interface Step {
            data class Send(val frame: String) : Step
            data object Ready : Step
            data class Fail(val kind: LinkFailureKind, val reason: String) : Step
        }

        fun receive(frame: String): Step {
            val o = parse(frame) ?: return protocol()
            return when {
                relayNonce == null && o.text("type") == "challenge" -> {
                    if ((o["v"] as? JsonPrimitive)?.intOrNull != VERSION) return Step.Fail(LinkFailureKind.Protocol, "The relay speaks a different version. Update the app and the relay together.")
                    val r = o.text("nonce")?.takeIf { it.length in 16..128 } ?: return protocol()
                    relayNonce = r
                    Step.Send(buildJsonObject { put("type", "auth"); put("role", role.wire); put("nonce", nonce); put("proof", phoneProof(token, r, nonce, role)) }.toString())
                }
                relayNonce != null && !ready && o.text("type") == "ready" -> {
                    val expected = relayProof(token, relayNonce!!, nonce)
                    if (!java.security.MessageDigest.isEqual(o.text("proof").orEmpty().toByteArray(), expected.toByteArray()))
                        return Step.Fail(LinkFailureKind.TokenMismatch, "The other end does not know the bridge token, so it was not trusted.")
                    ready = true
                    Step.Ready
                }
                else -> protocol()
            }
        }

        private fun protocol() = Step.Fail(LinkFailureKind.Protocol, "That address did not answer like a Deskbot relay.")
    }
}
