package com.rishitgoklani.hermes_front_mobile

import android.app.Application
import com.rishitgoklani.hermes_front_mobile.data.vscreen.AccessibilityVirtualTree
import com.rishitgoklani.hermes_front_mobile.data.vscreen.AndroidAppResolver
import com.rishitgoklani.hermes_front_mobile.data.vscreen.SuHostLauncher
import com.rishitgoklani.hermes_front_mobile.data.vscreen.host.VScreenHostMain
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.AuditLog
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.ActOnVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.CloseVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.LaunchOnVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.ObserveVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.OpenVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.RemoteVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualScreenSession
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualScreenStatus
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualScreenUseCases
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualTreeLadder
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.vscreenCapabilities

/** Wiring for the agent's virtual screen: the root host behind the ports, one session, its tools. */
class VirtualScreenWiring(app: Application, audit: AuditLog) {
    private val remote = RemoteVirtualScreen(SuHostLauncher({ app.applicationInfo.sourceDir }, VScreenHostMain::class.java.name))
    val session = VirtualScreenSession(remote, remote, VirtualTreeLadder(listOf(AccessibilityVirtualTree(), remote)))

    val capabilities: List<Capability> = vscreenCapabilities(
        VirtualScreenUseCases(
            OpenVirtualScreen(session, AndroidAppResolver(app), LaunchOnVirtualScreen(remote)),
            ObserveVirtualScreen(session),
            ActOnVirtualScreen(session),
            CloseVirtualScreen(session),
            VirtualScreenStatus(session),
        ),
        audit,
    )
}
