package com.rishitgoklani.hermes_front_mobile.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rishitgoklani.hermes_front_mobile.domain.root.RootAccess
import com.rishitgoklani.hermes_front_mobile.domain.root.RootStatus
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessItem
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessKind
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessStatus
import com.rishitgoklani.hermes_front_mobile.domain.setup.PhoneAccessPort
import com.rishitgoklani.hermes_front_mobile.domain.setup.ReadPhoneAccess
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PhoneSetupUiState(
    val items: List<AccessStatus> = emptyList(),
    val root: RootStatus = RootStatus.Unknown,
    val checkingRoot: Boolean = false,
    val message: String = "",
)

class PhoneSetupViewModel(private val phone: PhoneAccessPort, private val root: RootAccess) : ViewModel() {
    private val read = ReadPhoneAccess(phone)
    private val _state = MutableStateFlow(PhoneSetupUiState(items = read()))
    val state: StateFlow<PhoneSetupUiState> = _state

    init { viewModelScope.launch { root.status.collect { s -> _state.update { it.copy(root = s) } } } }
    init { viewModelScope.launch { root.isRooted() } }

    /** Re-reads every status; called when the user comes back from a settings page or a permission dialog. */
    fun refresh() { _state.update { it.copy(items = read(), message = "") } }

    /** Permissions go to [request] (the activity shows the dialog); everything else opens its settings page. */
    fun allow(item: AccessItem, request: (List<String>) -> Unit) {
        val permissions = if (item.kind == AccessKind.Permission) phone.permissions(item) else emptyList()
        if (permissions.isNotEmpty()) request(permissions)
        else if (!phone.open(item)) _state.update { it.copy(message = "This phone has no page for ${item.title}. Look for it in Android Settings.") }
    }

    fun openAppInfo() { if (!phone.openAppInfo()) _state.update { it.copy(message = "Open Android Settings > Apps > Deskbot.") } }

    fun recheckRoot() {
        if (_state.value.checkingRoot) return
        _state.update { it.copy(checkingRoot = true) }
        viewModelScope.launch { root.recheck(); _state.update { it.copy(checkingRoot = false, items = read()) } }
    }
}
