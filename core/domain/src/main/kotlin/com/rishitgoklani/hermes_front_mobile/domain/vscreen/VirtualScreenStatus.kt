package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Whether a virtual screen is open and what is on it. Always answers: it changes nothing and shows no screen content. */
class VirtualScreenStatus(private val session: VirtualScreenSession) {
    operator fun invoke(): ActionResult {
        val s = session.current()
        val text = when (s.phase) {
            VPhase.Closed -> "No virtual screen is open."
            VPhase.Agent -> "The virtual screen is open with ${s.app}."
            VPhase.User -> "The virtual screen is open with ${s.app}, and you have taken it over."
        }
        return ActionResult.completed(text, buildJsonObject {
            put("open", s.phase != VPhase.Closed); put("holder", s.phase.name.lowercase())
            if (s.app.isNotEmpty()) put("app", s.app)
            if (s.goal.isNotEmpty()) put("goal", s.goal)
        })
    }
}
