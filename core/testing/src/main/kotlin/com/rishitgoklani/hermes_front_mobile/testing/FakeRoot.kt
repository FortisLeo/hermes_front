package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.root.PublicRadios
import com.rishitgoklani.hermes_front_mobile.domain.root.RadioKind
import com.rishitgoklani.hermes_front_mobile.domain.root.RootAccess
import com.rishitgoklani.hermes_front_mobile.domain.root.RootStatus
import kotlinx.coroutines.flow.MutableStateFlow

/** [rooted] is what the next probe finds; [known] false means nothing has been probed yet. */
class FakeRootAccess(var rooted: Boolean = false, known: Boolean = true) : RootAccess {
    private fun answer() = if (rooted) RootStatus.Rooted else RootStatus.NotRooted
    override val status = MutableStateFlow(if (known) answer() else RootStatus.Unknown)
    var rechecks = 0
    override suspend fun isRooted(): Boolean { if (status.value == RootStatus.Unknown) status.value = answer(); return status.value == RootStatus.Rooted }
    override suspend fun recheck(): Boolean { rechecks++; status.value = answer(); return rooted }
}

class FakePublicRadios(var on: Boolean? = false, var opens: Boolean = true) : PublicRadios {
    val opened = mutableListOf<RadioKind>()
    override suspend fun isOn(radio: RadioKind): Boolean? = on
    override suspend fun openSettings(radio: RadioKind): Boolean { if (opens) opened += radio; return opens }
}
