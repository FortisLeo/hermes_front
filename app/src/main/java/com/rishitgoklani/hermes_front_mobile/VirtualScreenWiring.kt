package com.rishitgoklani.hermes_front_mobile

import android.app.Application
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.ProgressReporter
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.ProgressVoice
import com.rishitgoklani.hermes_front_mobile.data.vscreen.AndroidScreenViewer
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewArea
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.WatchableGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import com.rishitgoklani.hermes_front_mobile.domain.safety.KillSwitch
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.CloseOnKillSwitch
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.KillSwitchGate
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VScreenAppPolicy
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VScreenSafety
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
class VirtualScreenWiring(app: Application, scope: CoroutineScope, audit: AuditLog, kill: KillSwitch, voice: ProgressVoice) {
    private val remote = RemoteVirtualScreen(log = { android.util.Log.i("DeskbotVScreen", it) }, launcher = SuHostLauncher({ app.applicationInfo.sourceDir }, VScreenHostMain::class.java.name))
    private val trees = VirtualTreeLadder(listOf(AccessibilityVirtualTree(), remote))
    private val safety = VScreenSafety(VScreenAppPolicy(app.packageName))
    private val viewer = AndroidScreenViewer(app)
    val session = VirtualScreenSession(remote, remote, trees, listOf(KillSwitchGate(kill), WatchableGate(viewer)), onHandover = { safety.forget() })
    private val preview = VirtualScreenPreview(app, scope, session, remote)
    /** Main-screen taps that would land on the preview window are refused: only the user presses its buttons. */
    val previewArea: PreviewArea = PreviewArea { preview.bounds() }

    init {
        scope.launch { CloseOnKillSwitch(session, kill).run() }
        preview.start()
    }

    /** The element tree of the virtual screen, or null; eval mode checks payments against it. */
    suspend fun tree(): UiNode? = session.current().display?.let { runCatching { session.readTree(it) }.getOrNull() }

    private val progress = ProgressReporter(session, voice)

    val capabilities: List<Capability> = vscreenCapabilities(
        VirtualScreenUseCases(
            OpenVirtualScreen(session, AndroidAppResolver(app), LaunchOnVirtualScreen(remote), safety, progress),
            ObserveVirtualScreen(session, safety),
            ActOnVirtualScreen(session, safety, progress),
            CloseVirtualScreen(session),
            VirtualScreenStatus(session),
        ),
        audit,
    )
}
