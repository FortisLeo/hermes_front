package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.testing.FakeAppResolver
import com.rishitgoklani.hermes_front_mobile.testing.FakeAuditLog
import com.rishitgoklani.hermes_front_mobile.testing.FakeVirtualScreen
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive

fun args(vararg pairs: Pair<String, Any>): JsonObject = buildJsonObject {
    pairs.forEach { (k, v) -> put(k, when (v) { is Int -> JsonPrimitive(v); is Boolean -> JsonPrimitive(v); else -> JsonPrimitive(v.toString()) }) }
}

val ActionResult.observationId: String get() = data!!["observation_id"]!!.jsonPrimitive.content

fun settingsScreen(vararg extra: UiNode) = UiNode(pkg = "com.android.settings", right = 720, bottom = 1280, children = listOf(
    UiNode(text = "Wi-Fi", pkg = "com.android.settings", left = 0, top = 600, right = 720, bottom = 700, clickable = true),
    UiNode(text = "Search", pkg = "com.android.settings", left = 0, top = 200, right = 720, bottom = 280, editable = true),
) + extra)

/** The virtual screen use cases over a fake phone. */
class VScreenFixture(gates: List<AgentGate> = emptyList(), screen: UiNode? = settingsScreen(), vararg apps: AppTarget) {
    val phone = FakeVirtualScreen(screen)
    val audit = FakeAuditLog()
    var now = 1_000L
    val safety = VScreenSafety(VScreenAppPolicy("com.deskbot"), PaymentHold({ now }))
    val session = VirtualScreenSession(phone, phone, phone, gates, clock = { now }, onHandover = { safety.forget() })
    val spoken = mutableListOf<String>()
    val progress = ProgressReporter(session, { spoken += it }, { now })
    val open = OpenVirtualScreen(session, FakeAppResolver(*apps), LaunchOnVirtualScreen(phone), safety, progress)
    val observe = ObserveVirtualScreen(session, safety)
    val act = ActOnVirtualScreen(session, safety, progress)
    val close = CloseVirtualScreen(session)
    val status = VirtualScreenStatus(session)
    val tools = vscreenCapabilities(VirtualScreenUseCases(open, observe, act, close, status), audit).associateBy { it.name }

    suspend fun opened(app: String = "Settings"): ActionResult = open(app)
    suspend fun act(id: String, vararg pairs: Pair<String, Any>) = act.invoke(args("observation_id" to id, *pairs))
}
