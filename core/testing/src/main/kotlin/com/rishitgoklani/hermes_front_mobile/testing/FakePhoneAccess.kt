package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessItem
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessKind
import com.rishitgoklani.hermes_front_mobile.domain.setup.AccessState
import com.rishitgoklani.hermes_front_mobile.domain.setup.PhoneAccessPort

/** Everything is missing unless set in [states]; records what was opened. */
class FakePhoneAccess(val states: MutableMap<AccessItem, AccessState> = mutableMapOf()) : PhoneAccessPort {
    val opened = mutableListOf<AccessItem>()
    var appInfoOpened = 0
    var canOpen = true
    override fun state(item: AccessItem) = states[item] ?: AccessState.Missing
    override fun permissions(item: AccessItem) = if (item.kind == AccessKind.Permission) listOf("permission.${item.name}") else emptyList()
    override fun open(item: AccessItem): Boolean { if (canOpen) opened += item; return canOpen }
    override fun openAppInfo(): Boolean { appInfoOpened++; return canOpen }
}
