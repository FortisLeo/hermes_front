package com.rishitgoklani.hermes_front_mobile.ui.connect

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.SettingsRepository
import com.rishitgoklani.hermes_front_mobile.domain.remote.CheckLine
import com.rishitgoklani.hermes_front_mobile.domain.remote.LinkStatus
import com.rishitgoklani.hermes_front_mobile.domain.remote.PairingString
import com.rishitgoklani.hermes_front_mobile.domain.remote.RelayTarget
import com.rishitgoklani.hermes_front_mobile.domain.remote.RemoteSettings
import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportPolicy
import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportVerdict
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ConnectHermesUiState(
    val hermesUrl: String = "",
    val apiKey: String = "",
    val relayUrl: String = "",
    val token: String = "",
    val relayEnabled: Boolean = false,
    val allowPrivateCleartext: Boolean = false,
    val pairing: String = "",
    val message: String = "",
    val isError: Boolean = false,
    val testing: Boolean = false,
    val results: List<CheckLine> = emptyList(),
    val link: LinkStatus = LinkStatus.Off,
) {
    /** The state holds the key, the token and the pairing string: keep them out of any printout. */
    override fun toString() = "ConnectHermesUiState(hermesUrl=$hermesUrl, relayUrl=$relayUrl, relayEnabled=$relayEnabled)"
}

/** Pairing with a Hermes on another machine. [test] runs the two-way connection test on what is in the fields, saved or not. */
class ConnectHermesViewModel(
    private val repo: SettingsRepository,
    private val test: suspend (HermesConfig, RelayTarget?) -> List<CheckLine>,
    link: StateFlow<LinkStatus>,
) : ViewModel() {
    private val _state = MutableStateFlow(ConnectHermesUiState())
    val state: StateFlow<ConnectHermesUiState> = _state

    init {
        // Only a change of the stored value replaces a field: other settings being saved must not undo what is being typed.
        viewModelScope.launch { repo.config.map { it.baseUrl to it.apiKey }.distinctUntilChanged().collect { (url, key) -> _state.update { it.copy(hermesUrl = url, apiKey = key) } } }
        viewModelScope.launch { repo.remote.distinctUntilChanged().collect { r -> _state.update { it.copy(relayUrl = r.relayUrl, relayEnabled = r.relayEnabled, allowPrivateCleartext = r.allowPrivateCleartext) } } }
        viewModelScope.launch { repo.bridgeToken.distinctUntilChanged().collect { t -> _state.update { it.copy(token = t) } } }
        viewModelScope.launch { link.collect { s -> _state.update { it.copy(link = s) } } }
    }

    private fun edit(change: (ConnectHermesUiState) -> ConnectHermesUiState) = _state.update { change(it).copy(message = "", isError = false, results = emptyList()) }
    fun onHermesUrl(v: String) = edit { it.copy(hermesUrl = v) }
    fun onApiKey(v: String) = edit { it.copy(apiKey = v) }
    fun onRelayUrl(v: String) = edit { it.copy(relayUrl = v) }
    fun onToken(v: String) = edit { it.copy(token = v) }
    fun onRelayEnabled(v: Boolean) = edit { it.copy(relayEnabled = v) }
    fun onAllowPrivateCleartext(v: Boolean) = edit { it.copy(allowPrivateCleartext = v) }
    fun onPairing(v: String) = edit { it.copy(pairing = v) }

    /** Fills the fields from a pairing string. Nothing is saved yet, and the private-network switch is never turned on by a paste. */
    fun applyPairing() {
        PairingString.parse(_state.value.pairing).fold(
            { p -> _state.update { s -> s.copy(
                pairing = "", results = emptyList(), isError = false,
                relayUrl = p.relayUrl.ifEmpty { s.relayUrl }, relayEnabled = s.relayEnabled || p.relayUrl.isNotEmpty(),
                hermesUrl = p.hermesUrl.ifEmpty { s.hermesUrl }, apiKey = p.apiKey.ifEmpty { s.apiKey }, token = p.token.ifEmpty { s.token },
                message = "Filled in from the pairing string. Check the addresses, test, then save.",
            ) } },
            { e -> _state.update { it.copy(message = e.message.orEmpty(), isError = true) } },
        )
    }

    private fun config(s: ConnectHermesUiState) = HermesConfig(baseUrl = s.hermesUrl.trim(), apiKey = s.apiKey.trim(), allowPrivateCleartext = s.allowPrivateCleartext)
    private fun target(s: ConnectHermesUiState) = if (s.relayEnabled) RelayTarget(s.relayUrl.trim(), s.token.trim(), s.allowPrivateCleartext) else null

    /** Refuses to store an address the app would never dial, and says why. */
    fun save() {
        val s = _state.value
        val problem = (s.hermesUrl.trim().takeIf { it.isNotEmpty() }?.let { TransportPolicy.check(it, s.allowPrivateCleartext, setOf("http", "https")) } as? TransportVerdict.Refused)?.let { "Hermes address: ${it.reason}" }
            ?: target(s)?.problem()?.let { "Relay: $it" }
        if (problem != null) { _state.update { it.copy(message = problem, isError = true) }; return }
        viewModelScope.launch {
            repo.saveBridgeToken(s.token)
            repo.saveRemote(RemoteSettings(s.relayEnabled, s.relayUrl.trim(), s.allowPrivateCleartext))
            repo.save(s.hermesUrl, s.apiKey)
            _state.update { it.copy(message = "Saved", isError = false) }
        }
    }

    fun testConnection() {
        val s = _state.value
        if (s.testing) return
        _state.update { it.copy(testing = true, results = emptyList(), message = "", isError = false) }
        viewModelScope.launch {
            try {
                val lines = test(config(s), target(s))
                _state.update { it.copy(testing = false, results = lines) }
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                _state.update { it.copy(testing = false, message = "The test could not run.", isError = true) }
            }
        }
    }
}
