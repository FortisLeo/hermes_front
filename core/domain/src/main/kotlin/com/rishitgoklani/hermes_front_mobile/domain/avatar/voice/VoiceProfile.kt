package com.rishitgoklani.hermes_front_mobile.domain.avatar.voice

import kotlinx.serialization.Serializable

/** The kind of voice a face gets. [label] is what the Avatars screen shows; [id] is what tools and settings use. */
@Serializable
enum class VoiceArchetype(val id: String, val label: String) {
    AnimeGirl("anime_girl", "Anime girl"),
    Lady("lady", "Lady"),
    Man("man", "Man"),
    Boy("boy", "Boy"),
    Kid("kid", "Kid"),
    /** Absurd characters, creatures and mascots (a banana, a skull, a muscle pigeon): a deep, heavy, theatrical voice. */
    HeavyCharacter("big_character", "Big character"),
    Robot("robot", "Robot"),
    /** No particular voice: the one chosen in Settings, unchanged. */
    Neutral("default", "Default voice");

    companion object {
        private val aliases = mapOf(
            "girl" to AnimeGirl, "anime" to AnimeGirl, "animegirl" to AnimeGirl, "woman" to Lady, "female" to Lady,
            "male" to Man, "guy" to Man, "child" to Kid, "heavy" to HeavyCharacter, "heavycharacter" to HeavyCharacter, "bigcharacter" to HeavyCharacter,
            "big" to HeavyCharacter, "deep" to HeavyCharacter, "monster" to HeavyCharacter, "creature" to HeavyCharacter, "mascot" to HeavyCharacter,
            "bot" to Robot, "neutral" to Neutral, "normal" to Neutral, "settings" to Neutral,
        )

        /** Lenient: "anime_girl", "Anime girl", "AnimeGirl", "big character", "monster"... Null when nothing matches (and for "auto"). */
        fun parse(text: String?): VoiceArchetype? {
            val key = text?.lowercase()?.filter { it.isLetter() } ?: return null
            if (key.isEmpty() || key == "auto" || key == "automatic") return null
            return entries.firstOrNull { it.id.filter(Char::isLetter) == key || it.name.lowercase() == key || it.label.lowercase().filter(Char::isLetter) == key } ?: aliases[key]
        }
    }
}

/**
 * How one face sounds. [liveVoice] is a Gemini prebuilt voice and [livePitch] shifts its playback (1 = as the model speaks);
 * [ttsPitch]/[ttsRate] multiply the persona's Android TTS voice on the Hermes path; [style] tells the model how to perform the voice ("" = no change).
 */
data class VoiceProfile(
    val archetype: VoiceArchetype,
    val liveVoice: String,
    val livePitch: Float,
    val ttsPitch: Float,
    val ttsRate: Float,
    val style: String,
    /** Who this face is (manner and catchphrases); "" = the bot's own character. */
    val personality: String = "",
)

/**
 * The voice recipe for every archetype, tuned per avatar: the avatar's id seeds which of the archetype's voices it gets and where its pitch sits
 * in the archetype's range, so two lady avatars never sound identical, yet each avatar always sounds the same.
 */
object VoiceProfiles {
    private class Recipe(val voices: List<String>, val pitch: ClosedFloatingPointRange<Float>, val ttsPitch: ClosedFloatingPointRange<Float>, val ttsRate: Float, val style: String)

    private val recipes: Map<VoiceArchetype, Recipe> = mapOf(
        // Youthful, bright and upbeat female voices, nudged up a little: the anime-heroine sound.
        VoiceArchetype.AnimeGirl to Recipe(listOf("Leda", "Zephyr", "Laomedeia", "Autonoe"), 1.08f..1.16f, 1.35f..1.5f, 1.06f,
            "Speak like a cheerful anime heroine: a bright, high, youthful voice that is bubbly, expressive and quick, with a playful little sound like \"ehehe\" or \"yay\" now and then when something delights you. Sweet and energetic, never breathy or babyish."),
        VoiceArchetype.Lady to Recipe(listOf("Kore", "Aoede", "Despina", "Sulafat"), 1.0f..1.04f, 1.12f..1.22f, 1.0f,
            "Speak in a warm, clear, graceful feminine voice: calm, confident and kind."),
        VoiceArchetype.Man to Recipe(listOf("Orus", "Iapetus", "Alnilam", "Rasalgethi"), 0.96f..1.0f, 0.84f..0.92f, 1.0f,
            "Speak in a relaxed, friendly masculine voice: steady, clear and easy-going."),
        VoiceArchetype.Boy to Recipe(listOf("Puck", "Fenrir", "Achird"), 1.04f..1.1f, 1.05f..1.15f, 1.05f,
            "Speak like an energetic young anime hero: upbeat, eager and a little cocky in a fun way."),
        VoiceArchetype.Kid to Recipe(listOf("Leda", "Puck"), 1.16f..1.24f, 1.55f..1.7f, 1.05f,
            "Speak like a small, excited, curious kid character: simple words, lots of wonder and quick bursts of enthusiasm."),
        // Deep male voices pitched down: heavy, booming and larger than life.
        VoiceArchetype.HeavyCharacter to Recipe(listOf("Algenib", "Charon", "Orus", "Alnilam"), 0.8f..0.88f, 0.6f..0.7f, 0.92f,
            "Speak like a big, larger-than-life cartoon character: a deep, heavy, booming voice, slow and theatrical, with dramatic pauses and a hearty laugh (\"ho ho!\") when something is funny. Grand words for small things, always friendly."),
        VoiceArchetype.Robot to Recipe(listOf("Iapetus", "Schedar", "Kore"), 0.94f..0.98f, 0.9f..0.95f, 1.0f,
            "Speak like a friendly little robot: even, precise and slightly clipped, with crisp diction and the occasional playful beep or boop."),
    )

    /** The voices [archetype] may get (empty for [VoiceArchetype.Neutral], which keeps the Settings voice). */
    fun voices(archetype: VoiceArchetype): List<String> = recipes[archetype]?.voices.orEmpty()

    /**
     * The profile for [archetype], varied by [seed] (the avatar id). [settingsVoice] is used for [VoiceArchetype.Neutral];
     * [pitch] replaces the automatic Live pitch when the user chose one.
     */
    fun of(archetype: VoiceArchetype, seed: String, settingsVoice: String, pitch: Float? = null): VoiceProfile {
        val r = recipes[archetype] ?: return VoiceProfile(VoiceArchetype.Neutral, settingsVoice, pitch?.let(LivePitchRange::clamp) ?: 1f, 1f, 1f, "")
        val h = stableHash(seed)
        val voice = r.voices[((h ushr 1) % r.voices.size)]
        val t = ((h ushr 8) and 0xFFFF) / 65535f
        return VoiceProfile(archetype, voice, pitch?.let(LivePitchRange::clamp) ?: round2(lerp(r.pitch, t)), round2(lerp(r.ttsPitch, t)), r.ttsRate, r.style)
    }

    private fun lerp(r: ClosedFloatingPointRange<Float>, t: Float) = r.start + (r.endInclusive - r.start) * t
    private fun round2(v: Float) = Math.round(v * 100f) / 100f

    /** FNV-1a plus an avalanche step over the UTF-8 bytes: stable across runs, devices and app versions (unlike identity hashes). Non-negative. */
    internal fun stableHash(s: String): Int {
        var h = 0x811C9DC5.toInt()
        for (b in s.encodeToByteArray()) { h = h xor (b.toInt() and 0xFF); h *= 0x01000193 }
        // Avalanche (murmur3 finalizer): without it ids that differ in the last character differ only in the low bits.
        h = h xor (h ushr 16); h *= 0x85EBCA6B.toInt(); h = h xor (h ushr 13); h *= 0xC2B2AE35.toInt(); h = h xor (h ushr 16)
        return h and 0x7FFFFFFF
    }
}

/** The playback pitches the Live speaker accepts: far enough to sound like a different character, near enough to stay intelligible. */
object LivePitchRange {
    const val MIN = 0.7f
    const val MAX = 1.4f
    fun clamp(p: Float): Float = if (p.isNaN()) 1f else p.coerceIn(MIN, MAX)
}

/** The Android TTS voice on the Hermes path: the persona's rate and pitch times the face's profile, kept within what TTS engines accept. */
object TtsVoice {
    fun rate(personaRate: Float, profile: VoiceProfile?): Float = (personaRate * (profile?.ttsRate ?: 1f)).coerceIn(0.5f, 2f)
    fun pitch(personaPitch: Float, profile: VoiceProfile?): Float = (personaPitch * (profile?.ttsPitch ?: 1f)).coerceIn(0.5f, 2f)
}
