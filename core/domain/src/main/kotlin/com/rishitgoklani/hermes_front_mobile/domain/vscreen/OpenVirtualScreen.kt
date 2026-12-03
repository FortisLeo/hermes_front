package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay

/** Opens an app on the virtual screen, creating the screen first when there is none. A screen made for an app that then fails to open is destroyed again. */
class OpenVirtualScreen(
    private val session: VirtualScreenSession,
    private val apps: AppResolver,
    private val launch: LaunchOnVirtualScreen,
    private val safety: VScreenSafety,
    private val progress: ProgressReporter,
    private val spec: VDisplaySpec = VDisplaySpec(),
    private val settleMs: Long = 800,
) {
    suspend operator fun invoke(app: String, goal: String = "", plan: List<String> = emptyList()): ActionResult = session.agent { fence ->
        if (app.isBlank()) throw VScreenException("Say which app to open.")
        val target = apps.resolve(app) ?: throw VScreenException("No single installed app matches $app. Look it up with app_list.")
        safety.openRefusal(target)?.let { throw VScreenRefused(VirtualScreenSession.denied(it)) }
        fence.check()
        val existing = session.current().display
        val display = existing ?: session.screen.create(spec)
        try {
            fence.check()
            launch(display, target)
            fence.check()
        } catch (e: Exception) {
            if (existing == null) withContext(NonCancellable) { session.screen.destroy() }
            if (e is CancellationException) throw e
            throw e
        }
        session.opened(display, target.label, goal)
        val announce = progress.planned(plan)?.let { "$it\n" }.orEmpty()
        delay(settleMs)
        val observation = session.look(display)
        session.requireStillOpen(display, fence)
        safety.readRefusal(observation.tree)?.let { throw VScreenRefused(VirtualScreenSession.denied(it)) }
        val (screen, data) = VirtualScreenSession.describe(observation, display)
        ActionResult.completed("Opened ${target.label} on the virtual screen.\n$announce$screen", data)
    }
}
