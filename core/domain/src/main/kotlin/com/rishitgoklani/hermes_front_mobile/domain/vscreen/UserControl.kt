package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import kotlinx.coroutines.CancellationException

/** What the user does to the agent's screen from the preview window. None of this goes through the agent's rules: it is their phone. */

/** Take over: from now on the agent is refused and the preview takes the user's finger. */
class TakeOverVirtualScreen(private val session: VirtualScreenSession) {
    operator fun invoke(): Boolean = session.takeOver()
}

class HandBackVirtualScreen(private val session: VirtualScreenSession) {
    operator fun invoke(): Boolean = session.handBack()
}

/** Stop: the screen and everything on it goes, at once, whoever holds it. */
class StopVirtualScreen(private val session: VirtualScreenSession) {
    suspend operator fun invoke() = session.stopByUser()
}

/** The user's own taps, swipes and back, in virtual screen coordinates. Only while they hold the screen. */
class TouchVirtualScreen(private val session: VirtualScreenSession) {
    suspend fun tap(x: Int, y: Int, long: Boolean = false) = held { session.input.tap(x, y, if (long) 800 else 60) }
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 250) = held { session.input.swipe(x1, y1, x2, y2, durationMs.coerceIn(50, 2_000)) }
    suspend fun back() = held { session.input.key(VKey.Back) }

    private suspend fun held(act: suspend () -> Boolean): Boolean =
        if (session.current().phase != VPhase.User) false
        else try { session.used(); act() } catch (e: CancellationException) { throw e } catch (e: Exception) { session.current(); false }
}

/**
 * "Open on my screen": moves the apps to the user's real screen, with their keyboard, and closes the virtual one. The virtual screen is
 * only destroyed once nothing is left on it, so a move that fails never throws the work away.
 */
class MoveVirtualScreenToPhone(private val session: VirtualScreenSession, private val tasks: VirtualTaskPort) {
    suspend operator fun invoke(): Boolean {
        val display = session.current().display ?: return false
        return try {
            session.takeOver()
            tasks.tasks().filter { it.displayId == display.id }.forEach { tasks.moveTask(it.taskId, 0) }
            if (tasks.tasks().any { it.displayId == display.id }) false else { session.shutdown(); true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            session.current(); false
        }
    }
}
