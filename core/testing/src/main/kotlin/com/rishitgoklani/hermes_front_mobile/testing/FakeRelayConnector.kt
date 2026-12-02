package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkFailure
import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkFailureKind
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayCheck
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayConnector
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayTarget
import kotlinx.coroutines.CompletableDeferred

/**
 * Each `serve` call takes the next entry of [attempts]: a connection that becomes ready (or not) and ends when [Attempt.end] is completed.
 * With no scripted attempt left, a connection becomes ready and stays up.
 */
class FakeRelayConnector : RelayConnector {
    class Attempt(val becomesReady: Boolean = true, val end: CompletableDeferred<LinkFailure> = CompletableDeferred())

    val attempts = ArrayDeque<Attempt>()
    val served = mutableListOf<RelayTarget>()
    val checked = mutableListOf<RelayTarget>()
    var checkResult: () -> RelayCheck = { RelayCheck(true, 100, 5, true) }
    var open = 0
        private set
    var handler: (suspend (String) -> String)? = null

    fun failing(kind: LinkFailureKind = LinkFailureKind.Network, message: String = "down", ready: Boolean = false) =
        Attempt(ready, CompletableDeferred(LinkFailure(kind, message))).also(attempts::addLast)

    override suspend fun serve(target: RelayTarget, onReady: () -> Unit, handle: suspend (String) -> String): Nothing {
        served += target
        handler = handle
        val attempt = attempts.removeFirstOrNull() ?: Attempt()
        if (attempt.becomesReady) onReady()
        open++
        try { throw attempt.end.await() } finally { open-- }
    }

    override suspend fun check(target: RelayTarget, handle: suspend (String) -> String): RelayCheck { checked += target; return checkResult() }
}
