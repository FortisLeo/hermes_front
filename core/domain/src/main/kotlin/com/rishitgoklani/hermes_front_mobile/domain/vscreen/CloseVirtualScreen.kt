package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult

/** The agent closes its screen; everything opened on it is closed with it. */
class CloseVirtualScreen(private val session: VirtualScreenSession) {
    suspend operator fun invoke(): ActionResult = session.agent(closing = true) {
        if (session.current().phase == VPhase.Closed) ActionResult.completed("No virtual screen is open.")
        else {
            session.shutdown()
            ActionResult.completed("Closed the virtual screen and everything on it.")
        }
    }
}
