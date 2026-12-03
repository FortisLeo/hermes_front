package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.AppResolver
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.AppTarget
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostActions
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplaySpec
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VKey
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VScreenException
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VTask
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualDisplayPort
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualTreeSource

/**
 * A phone with a virtual screen in memory: records every input, keeps a task list, and shows [screen] on the virtual display.
 * It is every virtual screen port at once, and the host side of the wire too.
 */
class FakeVirtualScreen(var screen: UiNode? = null) : HostActions, VirtualDisplayPort, VirtualTreeSource {
    private var current: VDisplay? = null
    var created = 0; var destroyed = 0
    var createFails: String? = null
    val inputs = mutableListOf<String>()
    val taskList = mutableListOf<VTask>()
    var picture: ByteArray? = byteArrayOf(1, 2, 3)
    var inputWorks = true
    var nextTaskId = 100
    /** What happens when an app is launched; the default puts a new task for it on the virtual display. */
    var onLaunch: FakeVirtualScreen.(String) -> String? = { component -> taskList += VTask(nextTaskId++, current!!.id, component.substringBefore('/'), true); null }
    /** Runs before each input, to change the screen or interrupt. */
    var beforeInput: suspend (String) -> Unit = {}
    val moved = mutableListOf<Pair<Int, Int>>(); val removed = mutableListOf<Int>(); val launched = mutableListOf<String>()

    override fun display(): VDisplay? = current
    override suspend fun create(spec: VDisplaySpec): VDisplay {
        createFails?.let { throw VScreenException(it) }
        current?.let { return it }
        created++
        return VDisplay(6 + created, spec.width, spec.height).also { current = it }
    }
    override suspend fun destroy() { if (current != null) { destroyed++; taskList.removeAll { it.displayId == current?.id }; current = null } }
    /** The host process died: the display is gone without anybody asking. */
    fun die() { taskList.removeAll { it.displayId == current?.id }; current = null }
    override suspend fun verify() { alive() }
    override suspend fun screenshot(maxWidth: Int): ByteArray? { alive(); return picture }
    override suspend fun tap(x: Int, y: Int, durationMs: Long) = input("tap $x,$y${if (durationMs > 300) " long" else ""}")
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = input("swipe $x1,$y1 $x2,$y2")
    override suspend fun key(key: VKey) = input("key ${key.name}")
    override suspend fun typeText(text: String) = input("type $text")
    override suspend fun tree(): UiNode? { alive(); return screen }
    override suspend fun tree(display: VDisplay): UiNode? = if (display.id == current?.id) screen else null
    override suspend fun tasks(): List<VTask> = taskList.toList()
    override suspend fun launch(component: String): String? { alive(); launched += component; return onLaunch(component) }
    override suspend fun moveTask(taskId: Int, displayId: Int): Boolean {
        moved += taskId to displayId
        taskList.replaceAll { if (it.taskId == taskId) it.copy(displayId = displayId) else it }
        return true
    }
    override suspend fun removeTask(taskId: Int): Boolean { removed += taskId; taskList.removeAll { it.taskId == taskId }; return true }

    private fun alive() = current ?: throw VScreenException("No virtual screen is open.")
    private suspend fun input(what: String): Boolean { alive(); beforeInput(what); alive(); if (inputWorks) inputs += what; return inputWorks }
}

class FakeAppResolver(vararg apps: AppTarget) : AppResolver {
    private val apps = apps.toList().ifEmpty { listOf(SETTINGS, CALCULATOR) }
    override suspend fun resolve(nameOrPackage: String): AppTarget? =
        apps.firstOrNull { it.label.equals(nameOrPackage, true) || it.packageName == nameOrPackage }

    companion object {
        val SETTINGS = AppTarget("Settings", "com.android.settings", "com.android.settings/.MainSettings")
        val CALCULATOR = AppTarget("Calculator", "com.android.calculator2", "com.android.calculator2/.Calculator")
    }
}
