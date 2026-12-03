package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Wire format between the app and its privileged screen host: one JSON object per line over the host process's stdin and stdout, so only
 * the process that started the host can talk to it (no socket, no port, no token).
 * Request `{"id":1,"op":"tap",...}`; reply `{"id":1,"ok":true,...}` or `{"id":1,"ok":false,"error":"..."}`.
 */
object HostProtocol {
    /** Printed once by the host when it is ready for requests. Lines without it before this one are noise from the runtime. */
    const val READY = "deskbot-vscreen-ready"
    val json = Json { ignoreUnknownKeys = true }

    fun request(id: Int, op: String, args: JsonObjectBuilder.() -> Unit = {}): String =
        buildJsonObject { put("id", id); put("op", op); args() }.toString()

    fun ok(id: Int, data: JsonObjectBuilder.() -> Unit = {}): String = buildJsonObject { put("id", id); put("ok", true); data() }.toString()
    fun error(id: Int, message: String): String = buildJsonObject { put("id", id); put("ok", false); put("error", message) }.toString()

    fun parse(line: String): JsonObject? = runCatching { json.parseToJsonElement(line).jsonObject }.getOrNull()
}

internal fun JsonObject.text(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.number(k: String): Int? = (this[k] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }
internal fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.longOrNull
internal fun JsonObject.flag(k: String): Boolean = (this[k] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false

/** [UiNode] over the wire. Defaults are left out to keep a screen small. */
object UiNodeCodec {
    fun encode(n: UiNode): JsonObject = buildJsonObject {
        if (n.text.isNotEmpty()) put("t", n.text)
        if (n.desc.isNotEmpty()) put("d", n.desc)
        if (n.id.isNotEmpty()) put("i", n.id)
        if (n.cls.isNotEmpty()) put("c", n.cls)
        if (n.pkg.isNotEmpty()) put("p", n.pkg)
        put("b", buildJsonArray { listOf(n.left, n.top, n.right, n.bottom).forEach { add(JsonPrimitive(it)) } })
        val f = buildString {
            if (n.clickable) append('c'); if (n.scrollable) append('s'); if (n.editable) append('e'); if (!n.enabled) append('x')
            if (n.focused) append('f'); if (n.password) append('w'); if (n.checked == true) append('y'); if (n.checked == false) append('n')
        }
        if (f.isNotEmpty()) put("f", f)
        if (n.children.isNotEmpty()) put("k", JsonArray(n.children.map(::encode)))
    }

    fun decode(o: JsonObject): UiNode {
        val b = (o["b"] as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull ?: 0 }.orEmpty()
        val f = o.text("f").orEmpty()
        return UiNode(
            text = o.text("t").orEmpty(), desc = o.text("d").orEmpty(), id = o.text("i").orEmpty(), cls = o.text("c").orEmpty(), pkg = o.text("p").orEmpty(),
            left = b.getOrElse(0) { 0 }, top = b.getOrElse(1) { 0 }, right = b.getOrElse(2) { 0 }, bottom = b.getOrElse(3) { 0 },
            clickable = 'c' in f, scrollable = 's' in f, editable = 'e' in f, enabled = 'x' !in f, focused = 'f' in f, password = 'w' in f,
            checked = if ('y' in f) true else if ('n' in f) false else null,
            children = (o["k"] as? JsonArray)?.map { decode(it.jsonObject) }.orEmpty(),
        )
    }
}
