package com.rishitgoklani.hermes_front_mobile.domain.remote

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.testing.FakeRelayConnector
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PairingAndConnectionTest {
    private val pairing = Json.parseToJsonElement(File("../../hermes-plugins/fixtures/relay-protocol.json").readText()).jsonObject["pairing"]!!.jsonObject
    private fun f(k: String) = pairing[k]!!.jsonPrimitive.content

    @Test fun readsThePairingStringTheRelayPrintsEvenWhenWrapped() {
        val wrapped = " " + f("encoded").chunked(40).joinToString("\n  ") + "\n"
        val p = PairingString.parse(wrapped).getOrThrow()
        assertEquals(PairingData(f("relay"), f("hermes"), f("key"), f("token")), p)
        assertFalse(f("token") in p.toString()); assertFalse(f("key") in p.toString())
    }

    @Test fun refusesOtherTextWithoutRepeatingIt() {
        listOf("hello", "deskbot1:!!!", "deskbot1:" + java.util.Base64.getUrlEncoder().encodeToString("[1]".toByteArray()), "deskbot1:e30", "deskbot1:" + "a".repeat(5000)).forEach {
            val e = PairingString.parse(it).exceptionOrNull()!!
            assertTrue(e.message!!.isNotBlank()); assertFalse(it.takeLast(20) in e.message!!)
        }
    }

    private var probe: HermesProbeResult = HermesProbeResult.Ok("0.23")
    private var probes = 0
    private val relay = FakeRelayConnector()
    private val test = TestRemoteConnection({ probes++; probe }, relay) { it }
    private val config = HermesConfig(baseUrl = "https://hermes.example.com", apiKey = "k")
    private val target = RelayTarget("wss://relay.example.com", "t".repeat(32), false)

    @Test fun bothDirectionsWorking() = runTest {
        val lines = test(config, target)
        assertEquals(listOf(CheckOutcome.Passed, CheckOutcome.Passed, CheckOutcome.Passed), lines.map { it.outcome })
        assertTrue("0.23" in lines[0].detail); assertTrue("100" in lines[1].detail)
    }

    @Test fun aForbiddenAddressOrMissingKeyFailsWithoutDialling() = runTest {
        assertEquals(CheckOutcome.Failed, test(config.copy(baseUrl = "http://hermes.example.com"), null)[0].outcome)
        assertEquals(CheckOutcome.Failed, test(config.copy(apiKey = ""), null)[0].outcome)
        assertEquals(CheckOutcome.Skipped, test(config.copy(baseUrl = ""), null)[0].outcome)
        assertEquals(0, probes)
        assertEquals(CheckOutcome.Failed, test(config, target.copy(token = "short"))[1].outcome); assertTrue(relay.checked.isEmpty())
    }

    @Test fun eachDirectionIsReportedOnItsOwn() = runTest {
        probe = HermesProbeResult.Failed("Hermes rejected the API key.")
        relay.checkResult = { throw LinkFailure(LinkFailureKind.TokenMismatch, "The relay rejected the bridge token.") }
        val lines = test(config, target)
        assertEquals("Hermes rejected the API key.", lines[0].detail); assertEquals("The relay rejected the bridge token.", lines[1].detail)
    }

    @Test fun saysWhenTheLinkIsDownOrHermesNeverAsked() = runTest {
        relay.checkResult = { RelayCheck(true, 3, null, false) }
        val lines = test(config, target)
        assertEquals(listOf(TestRemoteConnection.TO_HERMES, TestRemoteConnection.TO_PHONE, "Live link", "Hermes tools"), lines.map { it.title })
        assertTrue("restart the Hermes gateway" in lines.last().detail)
        relay.checkResult = { RelayCheck(false, 0, null, false) }
        assertEquals(CheckOutcome.Failed, test(config, target)[1].outcome)
    }

    @Test fun withTheRelayOffARemoteHermesIsWarnedAndALocalOneIsFine() = runTest {
        assertEquals(CheckOutcome.Warning, test(config, null)[1].outcome)
        assertEquals(CheckOutcome.Skipped, test(config.copy(baseUrl = "http://127.0.0.1:8642"), null)[1].outcome)
    }
}
