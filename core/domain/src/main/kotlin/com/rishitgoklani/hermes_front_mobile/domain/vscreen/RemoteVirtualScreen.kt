package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Port: the pipe to a running screen host. [exchange] sends one line and returns the reply line, and throws when the host is gone or too slow. */
interface HostLink {
    suspend fun exchange(line: String, timeoutMs: Long): String
    fun close()
}

/** Port: starts a screen host. Throws [VScreenException] when it cannot (no root, old Android). */
fun interface HostLauncher {
    suspend fun launch(): HostLink
}

/**
 * The virtual screen as the app sees it: every port is a request to the privileged host. The host starts with [create] and ends with
 * [destroy]; if it dies in between, the display is gone with it and every later call says so.
 */
class RemoteVirtualScreen(private val log: (String) -> Unit = {}, private val launcher: HostLauncher) : VirtualDisplayPort, VirtualInputPort, VirtualTaskPort, VirtualTreeSource {
    private val mutex = Mutex()
    @Volatile private var link: HostLink? = null
    @Volatile private var current: VDisplay? = null
    private var seq = 0

    override fun display(): VDisplay? = current

    override suspend fun create(spec: VDisplaySpec): VDisplay = mutex.withLock {
        current?.let { return@withLock it }
        link?.close()
        link = launcher.launch()
        try {
            val r = call("create", 20_000) { put("width", spec.width); put("height", spec.height); put("dpi", spec.dpi) }
            VDisplay(r.number("display") ?: 0, r.number("width") ?: spec.width, r.number("height") ?: spec.height).also { current = it }
        } catch (e: Exception) {
            drop()
            if (e is CancellationException) throw e
            throw VScreenException("This phone would not create a virtual screen.")
        }
    }

    override suspend fun destroy() = mutex.withLock {
        if (current != null) try { call("destroy", 5_000) } catch (e: CancellationException) { throw e } catch (e: Exception) { /* closing the pipe ends the host, and the display with it */ }
        drop()
    }

    override suspend fun verify() {
        val answered = request("ping", 5_000).number("display")
        if (answered != current?.id) { mutex.withLock { drop() }; throw VScreenException(STOPPED) }
    }

    override suspend fun screenshot(maxWidth: Int): ByteArray? = request("shot") { put("max_width", maxWidth) }.text("jpeg")?.let { java.util.Base64.getDecoder().decode(it) }

    override suspend fun tap(x: Int, y: Int, durationMs: Long) = request("tap") { put("x", x); put("y", y); put("ms", durationMs) }.flag("done")
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) =
        request("swipe") { put("x1", x1); put("y1", y1); put("x2", x2); put("y2", y2); put("ms", durationMs) }.flag("done")
    override suspend fun key(key: VKey) = request("key") { put("key", key.name) }.flag("done")
    override suspend fun typeText(text: String) = request("text") { put("text", text) }.flag("done")

    override suspend fun tree(display: VDisplay): UiNode? =
        if (display.id != current?.id) null else request("tree", 15_000).get("tree")?.let { UiNodeCodec.decode(it.jsonObject) }

    override suspend fun tasks(): List<VTask> = (request("tasks")["tasks"] as? JsonArray).orEmpty().map { it.jsonObject }
        .map { VTask(it.number("task") ?: -1, it.number("display") ?: -1, it.text("package").orEmpty(), it.flag("visible")) }

    override suspend fun launch(component: String): String? = request("launch", 25_000) { put("component", component) }.text("refused")
    override suspend fun moveTask(taskId: Int, displayId: Int) = request("move_task") { put("task", taskId); put("display", displayId) }.flag("done")
    override suspend fun removeTask(taskId: Int) = request("remove_task") { put("task", taskId) }.flag("done")

    private suspend fun request(op: String, timeoutMs: Long = 10_000, args: JsonObjectBuilder.() -> Unit = {}): JsonObject = mutex.withLock {
        if (current == null) throw VScreenException(CLOSED)
        call(op, timeoutMs, args)
    }

    /**
     * Sends one request; the caller holds [mutex]. Once sent, the exchange is finished even if the caller is cancelled meanwhile (a screen
     * refresh that is no longer wanted must not cost the screen): a half-done exchange would leave the next reply out of step. A broken or
     * silent pipe drops the display; a refusal by the host keeps it.
     */
    private suspend fun call(op: String, timeoutMs: Long, args: JsonObjectBuilder.() -> Unit = {}): JsonObject {
        val pipe = link ?: throw VScreenException(CLOSED)
        currentCoroutineContext().ensureActive()
        val id = ++seq
        val reply = withContext(NonCancellable) {
            val answer = try {
                HostProtocol.parse(pipe.exchange(HostProtocol.request(id, op, args), timeoutMs))?.takeIf { it.number("id") == id }
            } catch (e: Exception) {   // includes the pipe's own time limit, which arrives as a cancellation
                log("$op failed: ${e::class.simpleName}: ${e.message}")
                null
            }
            if (answer == null) { log("host dropped: no usable reply to $op"); drop() }
            answer
        }
        currentCoroutineContext().ensureActive()
        reply ?: throw VScreenException(STOPPED)
        if (!reply.flag("ok")) throw VScreenException("The virtual screen refused that: ${reply.text("error").orEmpty().take(120)}")
        return reply
    }

    private fun drop() { link?.close(); link = null; current = null }

    companion object {
        const val CLOSED = "No virtual screen is open."
        const val STOPPED = "The virtual screen stopped unexpectedly. Open it again if you still need it."
    }
}
