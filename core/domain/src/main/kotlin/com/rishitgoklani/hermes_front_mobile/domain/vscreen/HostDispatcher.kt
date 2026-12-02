package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the privileged host process can do. Implemented with framework calls on the device; everything acts on the one display it created. */
interface HostActions : VirtualInputPort, VirtualTaskPort {
    fun display(): VDisplay?
    suspend fun create(spec: VDisplaySpec): VDisplay
    suspend fun destroy()
    suspend fun screenshot(maxWidth: Int): ByteArray?
    suspend fun tree(): UiNode?
}

/** Host side of [HostProtocol]: checks one request and runs it. Requests that name a point outside the display, or arrive with no display, are refused. */
class HostDispatcher(private val actions: HostActions) {
    suspend fun handle(line: String): String {
        val request = HostProtocol.parse(line) ?: return HostProtocol.error(-1, "not a request")
        val id = request.number("id") ?: -1
        return try {
            val data = run(request)
            HostProtocol.ok(id) { data.forEach { (k, v) -> put(k, v) } }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Reflection wraps the real reason; report that one.
            val cause = generateSequence(e) { it.cause }.last()
            HostProtocol.error(id, cause.message ?: cause::class.java.simpleName)
        }
    }

    private suspend fun run(r: JsonObject): JsonObject = when (val op = r.text("op")) {
        "create" -> {
            check(actions.display() == null) { "a display already exists" }
            val d = VDisplaySpec(need(r, "width").coerceIn(240, 1440), need(r, "height").coerceIn(240, 2560), need(r, "dpi").coerceIn(120, 640))
            val made = actions.create(d)
            buildJsonObject { put("display", made.id); put("width", made.width); put("height", made.height) }
        }
        "destroy" -> done { actions.destroy(); true }
        "shot" -> {
            live()
            val jpeg = actions.screenshot((r.number("max_width") ?: 720).coerceIn(80, 1440))
            buildJsonObject { if (jpeg != null) put("jpeg", java.util.Base64.getEncoder().encodeToString(jpeg)) }
        }
        "tap" -> { val d = live(); val (x, y) = point(d, r, "x", "y"); done { actions.tap(x, y, duration(r, 60)) } }
        "swipe" -> { val d = live(); val (x1, y1) = point(d, r, "x1", "y1"); val (x2, y2) = point(d, r, "x2", "y2"); done { actions.swipe(x1, y1, x2, y2, duration(r, 300)) } }
        "key" -> { live(); val key = VKey.entries.firstOrNull { it.name == r.text("key") } ?: error("key not allowed"); done { actions.key(key) } }
        "text" -> { live(); val t = r.text("text") ?: error("text required"); require(t.length <= MAX_TEXT) { "text too long" }; done { actions.typeText(t) } }
        "tree" -> { live(); val t = actions.tree(); buildJsonObject { if (t != null) put("tree", UiNodeCodec.encode(t)) } }
        "tasks" -> buildJsonObject {
            put("tasks", JsonArray(actions.tasks().map { t -> buildJsonObject { put("task", t.taskId); put("display", t.displayId); put("package", t.packageName); put("visible", t.visible) } }))
        }
        "launch" -> {
            live()
            val component = r.text("component").orEmpty()
            require(COMPONENT.matches(component)) { "not a component" }
            val refused = actions.launch(component)
            buildJsonObject { if (refused != null) put("refused", refused) }
        }
        "move_task" -> done { actions.moveTask(need(r, "task"), need(r, "display")) }
        "remove_task" -> done { actions.removeTask(need(r, "task")) }
        "ping" -> buildJsonObject { actions.display()?.let { put("display", it.id) } }
        else -> error("unknown op $op")
    }

    private inline fun done(block: () -> Boolean): JsonObject { val ok = block(); return buildJsonObject { put("done", ok) } }
    private fun need(r: JsonObject, k: String) = r.number(k) ?: error("$k required")
    private fun duration(r: JsonObject, default: Long) = (r.long("ms") ?: default).coerceIn(1, 5_000)
    private fun live(): VDisplay = actions.display() ?: error("no virtual display")
    private fun point(d: VDisplay, r: JsonObject, kx: String, ky: String): Pair<Int, Int> {
        val x = need(r, kx); val y = need(r, ky)
        require(x in 0 until d.width && y in 0 until d.height) { "point $x,$y is outside the virtual screen" }
        return x to y
    }

    companion object {
        const val MAX_TEXT = 2_000
        val COMPONENT = Regex("""[A-Za-z][A-Za-z0-9_.]*/[A-Za-z0-9_.$]+""")
    }
}
