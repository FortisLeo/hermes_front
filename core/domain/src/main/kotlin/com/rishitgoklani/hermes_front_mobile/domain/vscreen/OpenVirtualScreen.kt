package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Opens an app on the virtual screen, creating the screen first when there is none. A screen made for an app that then fails to open is destroyed again. */
class OpenVirtualScreen(
    private val session: VirtualScreenSession,
    private val apps: AppResolver,
    private val launch: LaunchOnVirtualScreen,
    private val spec: VDisplaySpec = VDisplaySpec(),
    private val settleMs: Long = 800,
) {
    suspend operator fun invoke(app: String, goal: String = ""): ActionResult = session.agent { fence ->
        if (app.isBlank()) throw VScreenException("Say which app to open.")
        val target = apps.resolve(app) ?: throw VScreenException("No single installed app matches $app. Look it up with app_list.")
        fence.check()
        val existing = session.current().display
        val display = existing ?: session.screen.create(spec)
        try {
            fence.check()
            launch(display, target)
        } catch (e: Exception) {
            if (existing == null) session.screen.destroy()
            if (e is CancellationException) throw e
            throw e
        }
        session.opened(display, target.label, goal)
        delay(settleMs)
        val (screen, data) = VirtualScreenSession.describe(session.look(display), display)
        ActionResult.completed("Opened ${target.label} on the virtual screen.\n$screen", data)
    }
}
