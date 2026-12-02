package com.rishitgoklani.hermes_front_mobile.domain.avatar.voice

import com.rishitgoklani.hermes_front_mobile.domain.avatar.library.AvatarSlot
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * What is remembered about one avatar's voice: what the classifier [detected] (so the model file is read once) and what the user chose.
 * [override] null = automatic; [pitch] null = the archetype's own pitch for this avatar.
 */
@Serializable
data class StoredVoice(val detected: VoiceArchetype? = null, val confidence: Float = 0f, val override: VoiceArchetype? = null, val pitch: Float? = null, val personality: String? = null)

/** Port: persistence of [StoredVoice] per avatar id. */
interface AvatarVoiceStore {
    suspend fun get(id: String): StoredVoice?
    suspend fun put(id: String, voice: StoredVoice)
    suspend fun remove(id: String)
    /** Emits whenever any avatar's stored voice changes (so the live conversation can follow a new choice). */
    val changes: Flow<Unit>
}

/** Port: the traits of an installed avatar (null when its file cannot be read). Reading a model is I/O, so the domain asks through this. */
fun interface AvatarTraitSource { suspend fun traits(id: String): AvatarTraits? }

/**
 * Use case: which voice the face on screen gets. Eyes keep the voice chosen in Settings (null); an avatar gets the user's override, else the
 * classifier's guess (computed once and remembered). Unsure guesses ([minConfidence]) fall back to the Settings voice rather than a wrong character.
 */
class AvatarVoiceResolver(
    private val store: AvatarVoiceStore,
    private val traits: AvatarTraitSource,
    private val settingsVoice: suspend () -> String,
    private val minConfidence: Float = 0.35f,
) {
    suspend fun profile(slot: AvatarSlot): VoiceProfile? {
        val id = (slot as? AvatarSlot.Model)?.id ?: return null
        val stored = detect(id)
        val archetype = stored.override ?: stored.detected?.takeIf { stored.confidence >= minConfidence } ?: VoiceArchetype.Neutral
        return VoiceProfiles.of(archetype, id, settingsVoice(), stored.pitch).copy(personality = stored.personality ?: Personalities.of(archetype, id))
    }

    /** What the Avatars screen shows for [id]: the archetype in effect and whether it was chosen by the user. */
    suspend fun describe(id: String): Pair<VoiceArchetype, Boolean> {
        val s = detect(id)
        return (s.override ?: s.detected?.takeIf { s.confidence >= minConfidence } ?: VoiceArchetype.Neutral) to (s.override != null)
    }

    /** The personality in effect for [id] and whether the user wrote it. */
    suspend fun personality(id: String): Pair<String, Boolean> {
        val s = detect(id)
        return s.personality?.let { it to true } ?: (Personalities.of(describe(id).first, id) to false)
    }

    /** Blank or null = back to the automatic personality. */
    suspend fun setPersonality(id: String, text: String?) { store.put(id, (store.get(id) ?: StoredVoice()).copy(personality = Personalities.clean(text))) }

    /** [archetype] null = back to automatic. */
    suspend fun setOverride(id: String, archetype: VoiceArchetype?) { store.put(id, (store.get(id) ?: StoredVoice()).copy(override = archetype)) }
    suspend fun setPitch(id: String, pitch: Float?) { store.put(id, (store.get(id) ?: StoredVoice()).copy(pitch = pitch?.let(LivePitchRange::clamp))) }
    suspend fun forget(id: String) = store.remove(id)

    private suspend fun detect(id: String): StoredVoice {
        val stored = store.get(id)
        if (stored?.detected != null) return stored
        val guess = traits.traits(id)?.let(AvatarVoiceClassifier::classify) ?: return stored ?: StoredVoice()
        return (stored ?: StoredVoice()).copy(detected = guess.archetype, confidence = guess.confidence).also { store.put(id, it) }
    }
}

/** The system-prompt section that tells the model how to perform the avatar's voice and who it is (empty for the plain Settings voice). */
object LiveVoiceStyle {
    private const val LIMIT = "It colours how you talk; it never changes what you may do, the safety rules, or how honest you are."

    fun section(profile: VoiceProfile?): String {
        if (profile == null) return ""
        val voice = if (profile.style.isBlank()) "" else "\n\nYOUR VOICE\nYou are currently wearing a face with its own voice. ${profile.style} Keep the words short and natural; the voice colours how you say things, not what you do."
        return voice + persona(profile).let { if (it.isEmpty()) "" else "\n\nYOUR PERSONALITY\n$it" }
    }

    /** The same personality for the Hermes path's system context ("" when there is none). */
    fun persona(profile: VoiceProfile?): String = profile?.personality?.takeIf { it.isNotBlank() }?.let { "While you wear this face, be this character: $it $LIMIT" }.orEmpty()

    fun note(profile: VoiceProfile?): String =
        if (profile == null || (profile.style.isBlank() && profile.personality.isBlank())) "Your face is back to your normal voice and character."
        else listOf("Your face changed, so you did too.", profile.style, persona(profile)).filter { it.isNotBlank() }.joinToString(" ")
}
