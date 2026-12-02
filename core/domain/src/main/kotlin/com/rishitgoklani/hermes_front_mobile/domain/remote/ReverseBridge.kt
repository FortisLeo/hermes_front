package com.rishitgoklani.hermes_front_mobile.domain.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/** Remote-Hermes preferences. The bridge token and the API key are stored with the other Hermes settings. */
data class RemoteSettings(val relayEnabled: Boolean = false, val relayUrl: String = "", val allowPrivateCleartext: Boolean = false)

/** Everything one connection needs. [toString] never shows the token. */
data class RelayTarget(val url: String, val token: String, val allowPrivateCleartext: Boolean) {
    override fun toString() = "RelayTarget(url=$url)"

    /** Why this target may not be dialled, or null when it may. */
    fun problem(): String? {
        if (url.isBlank()) return "Enter the relay address."
        (TransportPolicy.check(url, allowPrivateCleartext, setOf("wss", "ws")) as? TransportVerdict.Refused)?.let { return it.reason }
        if (token.length < RelayProtocol.MIN_TOKEN) return "The bridge token is missing or too short (at least ${RelayProtocol.MIN_TOKEN} characters). Copy it from the relay."
        return null
    }
}

enum class LinkFailureKind { Refused, TokenMismatch, Certificate, Network, Protocol }

/** Why a relay connection ended; the message is written for the user and carries no secret. */
class LinkFailure(val kind: LinkFailureKind, message: String) : java.io.IOException(message)

/** Port: the outbound connection to the relay. */
interface RelayConnector {
    /**
     * Connects, authenticates, calls [onReady] and answers bridge requests with [handle] until the connection ends.
     * Never returns normally: it throws [LinkFailure] (or is cancelled).
     */
    suspend fun serve(target: RelayTarget, onReady: () -> Unit, handle: suspend (String) -> String): Nothing

    /** A short second connection that asks the relay to try the way back to this phone. Throws [LinkFailure]. */
    suspend fun check(target: RelayTarget, handle: suspend (String) -> String): RelayCheck
}

sealed interface LinkStatus {
    data object Off : LinkStatus
    data object Connecting : LinkStatus
    data object Connected : LinkStatus
    /** The settings themselves are not acceptable; nothing is retried until they change. */
    data class Refused(val reason: String) : LinkStatus
    data class Retrying(val reason: String, val inSeconds: Long) : LinkStatus

    fun describe(): String = when (this) {
        Off -> "off"
        Connecting -> "connecting"
        Connected -> "connected"
        is Refused -> "not allowed: $reason"
        is Retrying -> "not connected, retrying in $inSeconds s: $reason"
    }
}

/** Doubles the wait up to a minute, with jitter so many phones do not return at the same instant. */
class Backoff(private val firstMs: Long = 1_000, private val maxMs: Long = 60_000, private val random: () -> Double = Math::random) {
    private var next = firstMs
    fun next(): Long = (next * (0.8 + 0.4 * random())).toLong().coerceAtMost(maxMs).also { next = (next * 2).coerceAtMost(maxMs) }
    /** The longest wait, for failures that a quick retry cannot fix. */
    fun longest(): Long { next = maxMs; return maxMs }
    fun reset() { next = firstMs }
}

/**
 * Use case: keep one outbound connection to the relay while it is switched on. The phone dials out (it is behind NAT), then serves the same
 * list/call protocol as the local bridge through [handle], so the token check, kill switch, deny lists and audit are the very same code.
 */
class ReverseBridge(
    private val targets: Flow<RelayTarget?>,
    private val connector: RelayConnector,
    private val handle: suspend (String) -> String,
    private val backoff: Backoff = Backoff(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** A connection must live this long before the wait starts small again; otherwise a relay that drops at once would be hammered. */
    private val stableMs: Long = 30_000,
    /** Told about connects and disconnects, for the audit log. */
    private val note: (event: String, detail: String) -> Unit = { _, _ -> },
) {
    private val _status = MutableStateFlow<LinkStatus>(LinkStatus.Off)
    val status: StateFlow<LinkStatus> = _status

    /** Runs until cancelled. A new target replaces the connection; null switches it off. */
    suspend fun run() {
        targets.distinctUntilChanged().collectLatest { target ->
            backoff.reset()
            if (target == null) { _status.value = LinkStatus.Off; return@collectLatest }
            target.problem()?.let { _status.value = LinkStatus.Refused(it); return@collectLatest }
            keepConnected(target)
        }
    }

    private suspend fun keepConnected(target: RelayTarget) {
        while (true) {
            var readyAt: Long? = null
            _status.value = LinkStatus.Connecting
            val failure = try {
                connector.serve(target, onReady = { readyAt = clock(); _status.value = LinkStatus.Connected; note("connected", target.url) }, handle = handle)
            } catch (e: CancellationException) {
                if (readyAt != null) note("closed", target.url)
                throw e
            } catch (e: LinkFailure) { e } catch (e: Exception) { LinkFailure(LinkFailureKind.Network, e.message ?: "connection failed") }
            val since = readyAt
            if (since != null) { note("disconnected", failure.message.orEmpty()); if (clock() - since >= stableMs) backoff.reset() }
            if (failure.kind == LinkFailureKind.Refused) { _status.value = LinkStatus.Refused(failure.message.orEmpty()); return }
            val wait = if (failure.kind == LinkFailureKind.TokenMismatch) backoff.longest() else backoff.next()
            _status.value = LinkStatus.Retrying(failure.message.orEmpty(), (wait + 999) / 1000)
            delay(wait)
        }
    }
}
