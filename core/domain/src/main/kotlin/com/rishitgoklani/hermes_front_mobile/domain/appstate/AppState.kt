package com.rishitgoklani.hermes_front_mobile.domain.appstate

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One sentence about a section of the app, sent to the model whenever that section changes. */
data class StateUpdate(val section: String, val text: String)

/**
 * One slice of what the app knows about itself (face, voice, safety, screen...). Add a slice by adding a provider to the registry.
 * [snapshot] is everything, complete and machine-readable; [changes] is the short speakable form, emitted first on collect and again on every change the model should react to.
 */
interface AppStateProvider {
    val section: String
    suspend fun snapshot(): JsonObject
    val changes: Flow<String>? get() = null
}

/** Every provider behind one door: a full snapshot for the `app_state` tool and a merged stream of changes for the live session. */
class AppStateRegistry(private val providers: List<AppStateProvider>) {
    val sections: List<String> get() = providers.map { it.section }

    /** All sections, or just [section]; null when that section does not exist. */
    suspend fun snapshot(section: String? = null): JsonObject? {
        val chosen = if (section == null) providers else providers.filter { it.section.equals(section, true) }
        if (chosen.isEmpty()) return null
        return buildJsonObject { chosen.forEach { p -> put(p.section, p.snapshot()) } }
    }

    fun updates(): Flow<StateUpdate> = merge(*providers.mapNotNull { p -> p.changes?.let { c -> c.map { StateUpdate(p.section, it) } } }.toTypedArray())
}

/** The `app_state` tool: the model (live or Hermes) reads the whole state of the app, or one section, whenever it is unsure. */
fun appStateCapability(registry: AppStateRegistry): Capability = Capability(
    "app_state",
    "Read the live state of the whole app: face (eyes or 3D avatar, mood, installed avatars), voice, safety, screen, persona, live settings. Call it whenever you are unsure what is on screen or what mode you are in instead of guessing; pass section to read just one.",
    """{"type":"object","properties":{"section":{"type":"string","description":"optional: one of ${registry.sections.joinToString(", ")}"}}}""",
) { args ->
    val section = args["section"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
    val snap = registry.snapshot(section) ?: return@Capability ActionResult.failed("unknown section '$section' (sections: ${registry.sections.joinToString()})")
    ActionResult.completed(if (section == null) "App state: ${registry.sections.joinToString()}" else "App state: $section", snap)
}
