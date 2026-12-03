package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import kotlinx.coroutines.delay

/**
 * Opens an app on the virtual display without ever taking the user's copy of it or opening it on the user's screen.
 * Before: refused when the app is on the user's screen right now, or can only exist once and already has a task elsewhere.
 * After: the task list is checked. A user task that moved to the virtual display is put back, a new task that landed on the user's
 * screen is removed, and either way the launch counts as failed. There is no retry without a display.
 */
class LaunchOnVirtualScreen(private val tasks: VirtualTaskPort, private val checks: Int = 10, private val checkEveryMs: Long = 400) {
    suspend operator fun invoke(display: VDisplay, app: AppTarget) {
        val before = tasks.tasks()
        val theirs = before.filter { it.packageName == app.packageName && it.displayId != display.id }
        if (theirs.any { it.displayId == MAIN && it.visible }) throw VScreenException("${app.label} is open on your screen right now. Close it or switch away first, then ask me again.")
        if (app.singleInstance && theirs.isNotEmpty()) throw VScreenException("${app.label} can only run once and you already have it open. Close it from your recent apps first.")
        tasks.launch(app.component)?.let { throw VScreenException("${app.label} would not open on the virtual screen.") }
        val userTasks = before.filter { it.displayId == MAIN }.map { it.taskId }.toSet()
        val known = before.map { it.taskId }.toSet()
        repeat(checks) {
            val now = tasks.tasks()
            val taken = now.filter { it.displayId == display.id && it.taskId in userTasks }
            if (taken.isNotEmpty()) {
                taken.forEach { tasks.moveTask(it.taskId, MAIN) }
                throw VScreenException("Opening ${app.label} would have moved your own copy, so I put it back.")
            }
            val strays = now.filter { it.displayId == MAIN && it.packageName == app.packageName && it.taskId !in known }
            if (strays.isNotEmpty()) {
                strays.forEach { tasks.removeTask(it.taskId) }
                throw VScreenException("${app.label} insists on opening on your screen, so I closed it again.")
            }
            if (now.any { it.displayId == display.id }) return
            delay(checkEveryMs)
        }
        throw VScreenException("${app.label} did not appear on the virtual screen.")
    }

    private companion object { const val MAIN = 0 }
}
