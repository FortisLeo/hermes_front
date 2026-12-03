package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Reads the virtual screen, optionally with a picture of it, and hands out the observation id the next action must name. */
class ObserveVirtualScreen(private val session: VirtualScreenSession, private val safety: VScreenSafety) {
    suspend operator fun invoke(screenshot: Boolean = false, maxNodes: Int = 80): ActionResult = session.agent { fence ->
        val display = session.requireDisplay()
        val observation = session.look(display)
        safety.readRefusal(observation.tree)?.let { throw VScreenRefused(VirtualScreenSession.denied(it)) }
        val picture = if (screenshot) session.screen.screenshot(display.width) ?: throw VScreenException("There is no picture of the virtual screen yet.") else null
        session.requireStillOpen(display, fence)   // and the user may have taken over while we were looking: then they get nothing
        val (text, data) = VirtualScreenSession.describe(observation, display, maxNodes.coerceIn(10, 200))
        val withPicture = if (picture == null) data else JsonObject(data + mapOf(
            "image_base64" to JsonPrimitive(java.util.Base64.getEncoder().encodeToString(picture)), "mime" to JsonPrimitive("image/jpeg")))
        ActionResult.completed(text, withPicture)
    }
}
