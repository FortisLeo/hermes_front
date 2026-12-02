package com.rishitgoklani.hermes_front_mobile.ui.connect

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.remote.CheckLine
import com.rishitgoklani.hermes_front_mobile.domain.remote.CheckOutcome
import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkStatus
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayTarget
import com.rishitgoklani.hermes_front_mobile.testing.FakeSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectHermesViewModelTest {
    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private val repo = FakeSettingsRepository(HermesConfig(apiKey = "old"))
    private val link = MutableStateFlow<LinkStatus>(LinkStatus.Off)
    private val tested = mutableListOf<Pair<HermesConfig, RelayTarget?>>()
    private var answer: () -> List<CheckLine> = { listOf(CheckLine("a", CheckOutcome.Passed, "b")) }
    private fun vm() = ConnectHermesViewModel(repo, { c, t -> tested += c to t; answer() }, link)
    private val pairing = Regex(""""encoded": "([^"]+)"""").find(File("../../hermes-plugins/fixtures/relay-protocol.json").readText())!!.groupValues[1]

    @Test fun showsWhatIsStoredAndTheLiveLinkState() {
        val vm = vm()
        assertEquals("old", vm.state.value.apiKey); assertFalse(vm.state.value.relayEnabled)
        link.value = LinkStatus.Connected
        assertEquals(LinkStatus.Connected, vm.state.value.link)
    }

    @Test fun aPairingStringFillsTheFieldsWithoutSaving() = runBlocking {
        val vm = vm(); vm.onPairing(pairing); vm.applyPairing()
        val s = vm.state.value
        assertEquals("wss://relay.example.net/deskbot", s.relayUrl); assertEquals("https://hermes.example.net", s.hermesUrl)
        assertTrue(s.relayEnabled); assertFalse(s.allowPrivateCleartext); assertEquals("", s.pairing)
        assertEquals("old", repo.config.first().apiKey)
        vm.save()
        assertEquals("fixture-api-key", repo.config.first().apiKey); assertTrue(repo.remote.first().relayEnabled); assertTrue(repo.bridgeToken.first().isNotEmpty())
    }

    @Test fun aDamagedPairingStringSaysSoAndChangesNothing() {
        val vm = vm(); vm.onPairing("deskbot1:@@@"); vm.applyPairing()
        assertTrue(vm.state.value.isError); assertEquals("old", vm.state.value.apiKey)
    }

    @Test fun neverSavesAnAddressItWouldNotDial() = runBlocking {
        val vm = vm()
        vm.onHermesUrl("http://hermes.example.com"); vm.save()
        assertTrue(vm.state.value.isError); assertEquals("http://127.0.0.1:8642", repo.config.first().baseUrl)
        vm.onHermesUrl("https://hermes.example.com"); vm.onRelayEnabled(true); vm.onRelayUrl("ws://192.168.1.4:8644"); vm.onToken("t".repeat(30)); vm.save()
        assertTrue(vm.state.value.message, vm.state.value.message.startsWith("Relay:"))
        vm.onAllowPrivateCleartext(true); vm.save()
        assertEquals("Saved", vm.state.value.message); assertTrue(repo.config.first().allowPrivateCleartext)
    }

    @Test fun testsWhatIsInTheFields() {
        val vm = vm(); vm.onHermesUrl("https://h.example"); vm.testConnection()
        assertEquals("https://h.example", tested.single().first.baseUrl); assertEquals(null, tested.single().second)
        assertEquals(1, vm.state.value.results.size); assertFalse(vm.state.value.testing)
        vm.onRelayEnabled(true); vm.onRelayUrl("wss://r.example"); vm.testConnection()
        assertEquals("wss://r.example", tested.last().second!!.url)
    }

    @Test fun aTestThatBlowsUpIsReportedNotThrown() {
        answer = { error("boom") }
        val vm = vm(); vm.testConnection()
        assertTrue(vm.state.value.isError); assertFalse(vm.state.value.testing)
    }

    @Test fun savingSomethingElseDoesNotUndoTyping() = runBlocking {
        val vm = vm(); vm.onHermesUrl("https://typing")
        repo.setFloatingAvatar(false)
        assertEquals("https://typing", vm.state.value.hermesUrl)
    }

    @Test fun theStateNeverPrintsSecrets() {
        val vm = vm(); vm.onToken("secret-token-value"); vm.onPairing("deskbot1:secret")
        assertFalse("secret" in vm.state.value.toString()); assertFalse("old" in vm.state.value.toString())
    }
}
