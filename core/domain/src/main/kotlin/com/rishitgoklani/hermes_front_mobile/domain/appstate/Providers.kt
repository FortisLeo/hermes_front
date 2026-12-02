package com.rishitgoklani.hermes_front_mobile.domain.appstate

import com.rishitgoklani.hermes_front_mobile.domain.BotState
import com.rishitgoklani.hermes_front_mobile.domain.a2ui.A2uiStore
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.ActiveSlotStore
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarLibrary
import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import com.rishitgoklani.hermes_front_mobile.domain.face.FaceController
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveActivity
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveAppState
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveSettingsRepository
import com.rishitgoklani.hermes_front_mobile.domain.safety.KillSwitch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where the user is in the app. The UI reports it; nothing else owns it. */
class UiContext {
    private val _screen = MutableStateFlow("face")
    val screen: StateFlow<String> = _screen
    private val _pip = MutableStateFlow(false)
    val pip: StateFlow<Boolean> = _pip
    private val _visible = MutableStateFlow(true)
    /** False while the app is minimised (no activity on screen). */
    val visible: StateFlow<Boolean> = _visible
    private val _floating = MutableStateFlow(false)
    /** True while the avatar floats over other apps. */
    val floating: StateFlow<Boolean> = _floating
    fun setVisible(v: Boolean) { _visible.value = v }
    fun setFloating(v: Boolean) { _floating.value = v }
    fun setScreen(name: String) { _screen.value = name }
    fun setPip(v: Boolean) { _pip.value = v }
}

/** Face: eyes or 3D avatar, which avatar, installed avatars, mood, reaction, gaze, eye tweaks. Pushes when the user swipes or picks another face. */
@OptIn(kotlinx.coroutines.FlowPreview::class)
class FaceStateProvider(private val slots: ActiveSlotStore, private val library: AvatarLibrary, private val face: FaceController) : AppStateProvider {
    override val section = "face"
    private companion object { /** A swipe passes through several slots while it loads (and may bounce back to the eyes if a model fails); only the face it settles on is worth telling the model. */ const val FACE_SETTLE_MS = 400L }
    override suspend fun snapshot(): JsonObject {
        val slot = slots.current(); val installed = library.all(); val f = face.state.value
        return buildJsonObject {
            put("mode", if (slot is AvatarSlot.Model) "avatar_3d" else "eyes")
            put("active_avatar", (slot as? AvatarSlot.Model)?.let { m -> installed.firstOrNull { it.id == m.id }?.name } ?.let(::JsonPrimitive) ?: JsonNull)
            put("installed_avatars", buildJsonArray { installed.forEach { add(buildJsonObject { put("id", it.id); put("name", it.name); put("status", it.status.name); put("active", slot == AvatarSlot.Model(it.id)) }) } })
            put("mood", f.mood.name); put("mood_intensity", f.moodIntensity)
            put("reaction", f.reaction?.name?.let(::JsonPrimitive) ?: JsonNull)
            put("gaze_x", f.lookX?.let(::JsonPrimitive) ?: JsonNull); put("gaze_y", f.lookY?.let(::JsonPrimitive) ?: JsonNull)
            put("eye_tweaks", buildJsonObject { put("size", f.tweaks.sizeScale); put("roundness", f.tweaks.roundness); f.tweaks.openness?.let { put("openness", it) }; f.tweaks.blinkRateSec?.let { put("blink_rate_s", it) }; f.tweaks.pupilScale?.let { put("pupil", it) } })
        }
    }
    override val changes: Flow<String> = combine(slots.slot(), library.entries()) { slot, entries -> LiveAppState.face(slot, entries) }.distinctUntilChanged().debounce(FACE_SETTLE_MS).distinctUntilChanged()
}

/** Voice: bot state, wake word on or off, whether a live conversation is open. Pushes when the wake word or the live conversation switches. */
class VoiceStateProvider(
    private val botState: StateFlow<BotState>, private val wakeEnabled: StateFlow<Boolean>, private val live: () -> LiveActivity?,
    private val liveReady: StateFlow<Boolean>,
) : AppStateProvider {
    override val section = "voice"
    override suspend fun snapshot() = buildJsonObject {
        put("bot_state", botState.value.name); put("wake_word_listening", wakeEnabled.value); put("backend", if (liveReady.value) "gemini_live" else "hermes")
        put("live_conversation_open", live()?.active?.value ?: false)
    }
    override val changes: Flow<String> = wakeEnabled.map { if (it) "The wake word is on: you are listening in the background." else "The wake word is off: you only listen when the user taps the wave." }.distinctUntilChanged()
}

/** Voice style: how the face on screen sounds (archetype, Gemini voice, pitch). Read on demand only. */
class VoiceStyleStateProvider(private val current: suspend () -> com.rishitgoklani.hermes_front_mobile.domain.avatar.voice.VoiceProfile?) : AppStateProvider {
    override val section = "voice_style"
    override suspend fun snapshot() = buildJsonObject {
        val p = current()
        put("voice_matches_avatar", p != null); put("archetype", p?.archetype?.id ?: "settings_voice"); p?.let { put("gemini_voice", it.liveVoice); put("pitch", it.livePitch) }
    }
}

/** Safety: kill switch and safe mode. Pushes when either flips, because they change what the bot may do. */
class SafetyStateProvider(private val kill: KillSwitch, private val safeMode: StateFlow<Boolean>) : AppStateProvider {
    override val section = "safety"
    override suspend fun snapshot() = buildJsonObject {
        put("kill_switch_active", kill.active.value); if (kill.active.value) put("kill_reason", kill.reason); put("safe_mode", safeMode.value)
    }
    override val changes: Flow<String> = combine(kill.active, safeMode) { k, s ->
        when { k -> "The kill switch is ON: phone actions are refused until the user resets it on the phone."; s -> "The app is in safe mode after repeated crashes: extras are off."; else -> "Kill switch and safe mode are off: phone actions work normally." }
    }.distinctUntilChanged()
}

/** Screen: which part of the app the user is looking at, picture-in-picture, and any screens Hermes put up. Pushes when the user moves. */
class ScreenStateProvider(private val ui: UiContext, private val a2ui: A2uiStore) : AppStateProvider {
    override val section = "screen"
    override suspend fun snapshot() = buildJsonObject {
        put("screen", ui.screen.value); put("picture_in_picture", ui.pip.value); put("app_minimised", !ui.visible.value); put("avatar_floating_bottom_right", ui.floating.value)
        put("a2ui_surfaces", buildJsonArray { a2ui.screens.value.keys.forEach { add(JsonPrimitive(it.name)) } })
    }
    override val changes: Flow<String> = combine(combine(ui.screen, ui.pip, a2ui.screens) { s, pip, ui2 -> Triple(s, pip, ui2) }, combine(ui.visible, ui.floating) { v, f -> v to f }) { (s, pip, ui2), (visible, floating) ->
        buildString {
            if (!visible) append(if (floating) "The app is minimised and your 3D avatar floats in the bottom right corner over other apps. " else "The app is minimised. ")
            else append(if (pip) "The app is in a small picture-in-picture window. " else "The user is on the ${s.replace('_', ' ')} screen. ")
            if (ui2.isNotEmpty()) append("Visible cards: ${ui2.keys.joinToString { it.name.lowercase() }}.")
        }.trim()
    }.distinctUntilChanged()
}

/** Persona: who the bot currently is. Read on demand only. */
class PersonaStateProvider(private val name: () -> String?, private val tone: () -> String?) : AppStateProvider {
    override val section = "persona"
    override suspend fun snapshot() = buildJsonObject { put("name", name() ?: "Deskbot"); tone()?.takeIf { it.isNotBlank() }?.let { put("tone", it) } }
}

/** Live settings without the key: model, voice, half duplex, idle timeout, tool breadth. Read on demand only. */
class LiveSettingsStateProvider(private val repo: LiveSettingsRepository) : AppStateProvider {
    override val section = "live_settings"
    override suspend fun snapshot(): JsonObject { val s = repo.settings.first(); return buildJsonObject {
        put("enabled", s.enabled); put("ready", s.ready); put("model", s.model); put("voice", s.voice); put("half_duplex", s.halfDuplex); put("idle_seconds", s.idleSeconds); put("all_tools", s.allTools); put("match_avatar_voice", s.matchAvatarVoice)
    } }
}
