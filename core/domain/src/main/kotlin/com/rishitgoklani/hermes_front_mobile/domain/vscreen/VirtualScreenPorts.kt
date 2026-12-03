package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode

/** Size of the agent's own screen. The default matches the width of a 720p phone, so apps lay out as they would on it. */
data class VDisplaySpec(val width: Int = 720, val height: Int = 1280, val dpi: Int = 280)

/** A virtual display that exists. [id] is never 0 (0 is the user's own screen). */
data class VDisplay(val id: Int, val width: Int, val height: Int) {
    init { require(id > 0) { "a virtual screen is never display 0" } }
}

/** An installed app that can be opened. [singleInstance]: Android keeps only one copy of it, so opening it elsewhere would move the user's. */
data class AppTarget(val label: String, val packageName: String, val component: String, val singleInstance: Boolean = false)

/** One task the system knows, and the display it is on. */
data class VTask(val taskId: Int, val displayId: Int, val packageName: String, val visible: Boolean)

/** The only keys that may be sent to the virtual screen. Home, power and volume act on the whole phone, so they are not here. */
enum class VKey(val code: Int) { Back(4), Up(19), Down(20), Left(21), Right(22), Tab(61), Enter(66), Delete(67), Escape(111) }

/** A virtual screen operation that did not happen. [message] is short and speakable. Nothing is ever retried on the user's own screen. */
class VScreenException(message: String) : Exception(message)

/** Port: lifecycle and pictures of the one virtual display. */
interface VirtualDisplayPort {
    /** The display that exists now, or null. */
    fun display(): VDisplay?
    suspend fun create(spec: VDisplaySpec = VDisplaySpec()): VDisplay
    /** Destroys the display and everything on it. Safe to call when there is none. */
    suspend fun destroy()
    /** Asks whoever holds the display whether it is still there; throws [VScreenException] when it is not. */
    suspend fun verify()
    /** A JPEG of the virtual display no wider than [maxWidth], or null when nothing has been drawn yet. */
    suspend fun screenshot(maxWidth: Int = 720): ByteArray?
}

/**
 * Port: input to the virtual display. There is deliberately no display parameter: an implementation can only reach the display it created,
 * so no call can land on the user's screen.
 */
interface VirtualInputPort {
    suspend fun tap(x: Int, y: Int, durationMs: Long = 60): Boolean
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300): Boolean
    suspend fun key(key: VKey): Boolean
    /** Replaces the text of the focused field on the virtual display. */
    suspend fun typeText(text: String): Boolean
}

/** Port: which tasks are where, and starting apps on the virtual display. */
interface VirtualTaskPort {
    suspend fun tasks(): List<VTask>
    /** Starts [component] on the virtual display as a new task. Returns null, or why the system refused. */
    suspend fun launch(component: String): String?
    suspend fun moveTask(taskId: Int, displayId: Int): Boolean
    suspend fun removeTask(taskId: Int): Boolean
}

/** Strategy: one way to read the element tree of a display. Returns null when it cannot. */
fun interface VirtualTreeSource {
    suspend fun tree(display: VDisplay): UiNode?
}

/** Port: finds an installed app by its name or package. */
fun interface AppResolver {
    suspend fun resolve(nameOrPackage: String): AppTarget?
}

/** Chain of responsibility over [VirtualTreeSource]s: the first one that answers wins. A source that throws is skipped. */
class VirtualTreeLadder(private val sources: List<VirtualTreeSource>) : VirtualTreeSource {
    override suspend fun tree(display: VDisplay): UiNode? {
        for (s in sources) {
            val t = try { s.tree(display) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null }
            if (t != null) return t
        }
        return null
    }
}
