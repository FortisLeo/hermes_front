package com.rishitgoklani.hermes_front_mobile.domain.remote

import com.rishitgoklani.hermes_front_mobile.testing.FakeRelayConnector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

@OptIn(ExperimentalCoroutinesApi::class)
class ReverseBridgeTest {
    private val token = "t".repeat(32)
    private val target = RelayTarget("wss://relay.example.net", token, false)
    private val targets = MutableStateFlow<RelayTarget?>(null)
    private val connector = FakeRelayConnector()
    private val notes = mutableListOf<String>()

    private fun TestScope.start(): ReverseBridge {
        val bridge = ReverseBridge(targets, connector, { "answer to $it" }, Backoff(1_000, 60_000) { 0.5 }, { testScheduler.currentTime }, note = { e, _ -> notes += e })
        backgroundScope.launch { bridge.run() }
        runCurrent()
        return bridge
    }

    @Test fun staysOffUntilSwitchedOnAndStopsWhenSwitchedOff() = runTest {
        val bridge = start()
        assertEquals(LinkStatus.Off, bridge.status.value); assertTrue(connector.served.isEmpty())
        targets.value = target; runCurrent()
        assertEquals(LinkStatus.Connected, bridge.status.value); assertEquals(1, connector.open)
        assertEquals("answer to x", connector.handler!!("x"))
        targets.value = null; runCurrent()
        assertEquals(LinkStatus.Off, bridge.status.value); assertEquals(0, connector.open)
        assertEquals(listOf("connected", "closed"), notes)
    }

    @Test fun neverDialsAnAddressTheRulesForbid() = runTest {
        val bridge = start()
        targets.value = RelayTarget("ws://relay.example.net", token, true); runCurrent()
        assertTrue(bridge.status.value is LinkStatus.Refused); assertTrue(connector.served.isEmpty())
    }

    @Test fun reconnectsWithGrowingWaits() = runTest {
        repeat(3) { connector.failing() }
        val bridge = start()
        targets.value = target; runCurrent()
        assertEquals(LinkStatus.Retrying("down", 1), bridge.status.value)
        advanceTimeBy(1_001); runCurrent()
        assertEquals(LinkStatus.Retrying("down", 2), bridge.status.value)
        advanceTimeBy(2_001); runCurrent()
        assertEquals(LinkStatus.Retrying("down", 4), bridge.status.value)
        advanceTimeBy(4_001); runCurrent()
        assertEquals(LinkStatus.Connected, bridge.status.value); assertEquals(4, connector.served.size)
    }

    @Test fun aRelayThatDropsAtOnceIsNotHammeredButAStableLinkStartsSmallAgain() = runTest {
        connector.failing(ready = true); connector.failing(ready = true)
        val stable = FakeRelayConnector.Attempt().also(connector.attempts::addLast)
        val bridge = start()
        targets.value = target; runCurrent()
        advanceTimeBy(1_001); runCurrent()
        assertEquals(LinkStatus.Retrying("down", 2), bridge.status.value)
        advanceTimeBy(2_001); runCurrent()
        advanceTimeBy(40_000)
        stable.end.complete(LinkFailure(LinkFailureKind.Network, "down")); runCurrent()
        assertEquals(LinkStatus.Retrying("down", 1), bridge.status.value)
    }

    @Test fun aWrongTokenWaitsTheLongestAndAChangeOfSettingsRetriesAtOnce() = runTest {
        connector.failing(LinkFailureKind.TokenMismatch, "wrong token")
        val bridge = start()
        targets.value = target; runCurrent()
        assertEquals(LinkStatus.Retrying("wrong token", 60), bridge.status.value)
        targets.value = target.copy(token = "u".repeat(32)); runCurrent()
        assertEquals(LinkStatus.Connected, bridge.status.value)
    }

    @Test fun backoffIsCappedAndJittered() {
        val b = Backoff(1_000, 8_000) { 1.0 }
        assertEquals(listOf(1_200L, 2_400L, 4_800L, 8_000L, 8_000L), List(5) { b.next() })
        b.reset(); assertEquals(1_200L, b.next())
    }

    @Test fun problemsAreExplainedWithoutTheExceptionText() {
        assertTrue("could not be found" in ConnectionProblems.explain(UnknownHostException("secret"), "Hermes"))
        assertTrue("running" in ConnectionProblems.explain(ConnectException("secret"), "Hermes"))
        assertTrue("certificate" in ConnectionProblems.explain(SSLHandshakeException("secret"), "Hermes"))
        assertTrue("secret" !in ConnectionProblems.explain(java.io.IOException("secret"), "Hermes"))
        assertEquals("not allowed here", ConnectionProblems.explain(TransportRefused("not allowed here"), "Hermes"))
    }
}
