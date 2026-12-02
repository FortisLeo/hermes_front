package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.AuditingExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.shell.AuditLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A list of strings argument; Gemini Live may send it as one JSON-encoded or newline-separated string. */
internal fun JsonObject.strings(k: String): List<String> = when (val v = this[k]) {
    is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    is JsonPrimitive -> v.contentOrNull?.let { s -> runCatching { (Json.parseToJsonElement(s) as JsonArray).mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }.getOrElse { s.split('\n') } }.orEmpty()
    else -> emptyList()
}

/** The virtual screen's use cases, one per tool. */
class VirtualScreenUseCases(
    val open: OpenVirtualScreen,
    val observe: ObserveVirtualScreen,
    val act: ActOnVirtualScreen,
    val close: CloseVirtualScreen,
    val status: VirtualScreenStatus,
)

private fun tool(name: String, description: String, schema: String, audit: AuditLog, executor: ActionExecutor) =
    Capability(name, description, schema, AuditingExecutor(name, executor, audit))

/** The agent's own screen as tools for Hermes and Gemini Live. All of them need root (see ToolRootNeeds). */
fun vscreenCapabilities(use: VirtualScreenUseCases, audit: AuditLog): List<Capability> = listOf(
    tool(
        "vscreen_open",
        "Open the app `app` on your own virtual screen, so you can work in it while the user keeps using the phone; app_open instead shows it to the user. For a task of several steps give goal and a short plan, and tell the user the plan. A small window lets them watch. The reply lists what is on that screen and an observation_id for vscreen_act. Call it again to open another app there; vscreen_close when finished. Needs a rooted phone.",
        """{"type":"object","properties":{"app":{"type":"string","description":"App label or package name"},"goal":{"type":"string","description":"The task in a few words, shown to the user"},"plan":{"type":"array","items":{"type":"string"},"description":"Up to 8 short steps"}},"required":["app"]}""",
        audit,
    ) { a -> use.open(a.text("app").orEmpty(), a.text("goal").orEmpty(), a.strings("plan")) },
    tool(
        "vscreen_observe",
        "Read your virtual screen (not the user's screen: that is ui_tree): its elements with centre x,y, and a fresh observation_id. screenshot=true also returns a picture of it. Use it after anything loads, or when vscreen_act says your look is out of date. Needs a rooted phone.",
        """{"type":"object","properties":{"screenshot":{"type":"boolean"},"max_nodes":{"type":"integer"}}}""",
        audit,
    ) { a -> use.observe(a.flag("screenshot"), a.number("max_nodes") ?: 80) },
    tool(
        "vscreen_act",
        "Do one thing on your virtual screen. action: tap or long_press (text, desc, id, or x and y), swipe (direction, or x,y,x2,y2), type (value goes into the focused field; tap it first) or key (key: back, enter, delete, tab, escape, up, down, left, right). Pass the observation_id from the latest reply; the reply gives the next one. With step_done and a short note, report progress. Never tap Pay, Place order or Buy now: ask first, and only after a yes repeat the call with confirm=true. UPI PINs and OTPs are the user's alone. Needs a rooted phone.",
        """{"type":"object","properties":{"action":{"type":"string","enum":["tap","long_press","swipe","type","key"]},"observation_id":{"type":"string","description":"From the latest vscreen_open, vscreen_observe or vscreen_act reply"},"text":{"type":"string","description":"Element to tap, by its text"},"desc":{"type":"string"},"id":{"type":"string","description":"resource id suffix"},"index":{"type":"integer"},"x":{"type":"integer"},"y":{"type":"integer"},"x2":{"type":"integer"},"y2":{"type":"integer"},"direction":{"type":"string","enum":["up","down","left","right"]},"value":{"type":"string","description":"Text to type"},"confirm":{"type":"boolean","description":"Only after the user said yes to a payment"},"step_done":{"type":"integer","description":"Number of the plan step this finishes"},"note":{"type":"string","description":"A few words of progress for the user"},"key":{"type":"string","enum":["back","enter","delete","tab","escape","up","down","left","right"]}},"required":["action","observation_id"]}""",
        audit,
    ) { a -> use.act(a) },
    tool(
        "vscreen_close",
        "Close your virtual screen and every app opened on it. Call it when the task there is finished or the user asks you to stop. Needs a rooted phone.",
        """{"type":"object","properties":{}}""",
        audit,
    ) { use.close() },
    tool(
        "vscreen_status",
        "Whether your virtual screen is open, which app is on it and who is holding it. Use it for \"what are you doing in the background\". Needs a rooted phone.",
        """{"type":"object","properties":{}}""",
        audit,
    ) { use.status() },
)
