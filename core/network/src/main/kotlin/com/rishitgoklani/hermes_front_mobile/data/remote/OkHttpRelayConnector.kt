package com.rishitgoklani.hermes_front_mobile.data.remote

import com.rishitgoklani.hermes_front_mobile.domain.remote.ConnectionProblems
import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkFailure
import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkFailureKind
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayCheck
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayConnector
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayProtocol
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayRole
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayTarget
import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportRefused
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** The relay connection over a WebSocket (wss, or ws where [SecureRoute] allows it). Nothing here logs frames or the token. */
class OkHttpRelayConnector(
    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS) // notices a dead link, and keeps NAT mappings open
        .build(),
    private val handshakeTimeoutMs: Long = 10_000,
    private val checkTimeoutMs: Long = 20_000,
    private val maxConcurrent: Int = 8,
) : RelayConnector {

    override suspend fun serve(target: RelayTarget, onReady: () -> Unit, handle: suspend (String) -> String): Nothing =
        session(target, RelayRole.Link) { socket, inbox ->
            onReady()
            val permits = Semaphore(maxConcurrent)
            coroutineScope {
                while (true) {
                    val request = RelayProtocol.request(inbox.next()) ?: continue
                    // Requests run side by side (a long recording must not block "what time is it"), a bounded number at once.
                    permits.acquire()
                    launch { try { socket.send(RelayProtocol.response(request.id, handle(request.line))) } finally { permits.release() } }
                }
            }
            throw LinkFailure(LinkFailureKind.Network, "The relay connection ended.")
        }

    override suspend fun check(target: RelayTarget, handle: suspend (String) -> String): RelayCheck =
        session(target, RelayRole.Probe) { socket, inbox ->
            socket.send(RelayProtocol.checkFrame)
            timed(checkTimeoutMs, "The relay did not finish the test in time.") {
                val one = Semaphore(1)
                var result: RelayCheck? = null
                while (result == null) {
                    val frame = inbox.next()
                    val request = RelayProtocol.request(frame)
                    // The test only ever needs the tool list, so nothing else is run for a probe.
                    if (request != null && RelayProtocol.methodOf(request.line) == "list") one.withPermit { socket.send(RelayProtocol.response(request.id, handle(request.line))) }
                    else result = RelayProtocol.checkResult(frame)
                }
                result!!
            }
        }

    private class Inbox(private val channel: Channel<String>) { suspend fun next(): String = channel.receive() }

    private suspend fun <T> session(target: RelayTarget, role: RelayRole, body: suspend (WebSocket, Inbox) -> T): T {
        target.problem()?.let { throw LinkFailure(LinkFailureKind.Refused, it) }
        val channel = Channel<String>(64)
        val prepared = try {
            // OkHttp spells ws/wss addresses as http/https internally; the policy treats them alike.
            SecureRoute.prepare(base, Request.Builder().url(target.url.trim()).build(), target.allowPrivateCleartext)
        } catch (e: TransportRefused) { throw LinkFailure(LinkFailureKind.Refused, e.message!!) }
        catch (e: IllegalArgumentException) { throw LinkFailure(LinkFailureKind.Refused, "That relay address is not valid.") }
        val socket = prepared.client.newWebSocket(prepared.request, Listener(channel))
        try {
            val inbox = Inbox(channel)
            val handshake = RelayProtocol.Handshake(target.token, role, nonce())
            timed(handshakeTimeoutMs, "The relay did not complete the sign-in in time.") {
                while (!handshake.ready) {
                    when (val step = handshake.receive(inbox.next())) {
                        is RelayProtocol.Handshake.Step.Send -> socket.send(step.frame)
                        is RelayProtocol.Handshake.Step.Fail -> throw LinkFailure(step.kind, step.reason)
                        RelayProtocol.Handshake.Step.Ready -> Unit
                    }
                }
            }
            return body(socket, inbox)
        } finally {
            socket.close(NORMAL, null)
            socket.cancel()
            channel.cancel()
        }
    }

    private suspend fun <T> timed(ms: Long, message: String, block: suspend () -> T): T =
        try { withTimeout(ms) { block() } } catch (e: TimeoutCancellationException) { throw LinkFailure(LinkFailureKind.Network, message) }

    private class Listener(private val channel: Channel<String>) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (text.length > RelayProtocol.MAX_FRAME || !channel.trySend(text).isSuccess) {
                channel.close(LinkFailure(LinkFailureKind.Protocol, "The relay sent more than the phone accepts."))
                webSocket.cancel()
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            channel.close(
                if (code == UNAUTHORIZED) LinkFailure(LinkFailureKind.TokenMismatch, "The relay rejected the bridge token. Copy the token from the relay again.")
                else LinkFailure(LinkFailureKind.Network, "The relay closed the connection.")
            )
            webSocket.close(NORMAL, null)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            channel.close(
                if (response != null) LinkFailure(LinkFailureKind.Protocol, "The server at the relay address answered HTTP ${response.code}. Check that the address points at the relay.")
                else LinkFailure(ConnectionProblems.kind(t), ConnectionProblems.explain(t, "the relay"))
            )
        }
    }

    private fun nonce(): String = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    companion object {
        /** WebSocket close code the relay uses for a failed sign-in. */
        const val UNAUTHORIZED = 4401
        private const val NORMAL = 1000
        private val random = SecureRandom()
    }
}
