package com.rishitgoklani.hermes_front_mobile.domain.sense

import com.rishitgoklani.hermes_front_mobile.domain.face.FaceController
import com.rishitgoklani.hermes_front_mobile.domain.face.Mood
import com.rishitgoklani.hermes_front_mobile.domain.face.Reaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the avatar does about a movement: a short reaction, perhaps a mood that lingers, perhaps a few spoken words. */
data class MotionResponse(
    val reaction: Reaction, val intensity: Float = 1f, val durationMs: Long = 2_000,
    val mood: Mood? = null, val moodMs: Long = 0, val line: String? = null,
)

/** Decides how to take a movement. Being shaken again and again makes the bot first dizzy, then annoyed. Spoken lines are rationed. */
class MotionReactionPolicy(private val memoryMs: Long = 30_000, private val lineGapMs: Long = 20_000) {
    private val shakes = ArrayDeque<Long>()
    private var spokeAt: Long? = null

    fun respond(kind: MotionKind, nowMs: Long): MotionResponse {
        val r = when (kind) {
            MotionKind.PickUp -> MotionResponse(Reaction.Startle, 0.7f)
            MotionKind.Knock -> MotionResponse(Reaction.Glance)
            MotionKind.PutDown -> MotionResponse(Reaction.Sigh, 0.6f)
            MotionKind.Tilt -> MotionResponse(Reaction.LookAround, 0.6f)
            MotionKind.Shake -> shaken(nowMs)
            MotionKind.FreeFall -> MotionResponse(Reaction.Startle, 1f, 2_500, Mood.Scared, 6_000, "Whoa! Careful, I'm falling!")
            MotionKind.FaceDown -> MotionResponse(Reaction.Yawn, 0.8f, 2_500, Mood.Sleepy, 20_000)
            MotionKind.FaceUp -> MotionResponse(Reaction.Wink, 1f, 1_500, Mood.Happy, 5_000)
            MotionKind.UpsideDown -> MotionResponse(Reaction.MindBlown, 0.8f, 2_500, Mood.Confused, 8_000, "Um, everything is upside down.")
            MotionKind.Rocking -> MotionResponse(Reaction.Yawn, 0.7f, 3_000, Mood.Sleepy, 12_000)
            MotionKind.Spin -> MotionResponse(Reaction.Dizzy, 1f, 3_000, Mood.Confused, 6_000)
        }
        if (r.line == null) return r
        if (spokeAt?.let { nowMs - it < lineGapMs } == true) return r.copy(line = null)
        spokeAt = nowMs
        return r
    }

    private fun shaken(nowMs: Long): MotionResponse {
        while (shakes.isNotEmpty() && nowMs - shakes.first() > memoryMs) shakes.removeFirst()
        shakes.addLast(nowMs)
        return if (shakes.size >= 3) MotionResponse(Reaction.EyeRoll, 1f, 2_000, Mood.Angry, 10_000, "Hey! Stop shaking me.")
        else MotionResponse(Reaction.Dizzy, 1f, 3_000, Mood.Surprised, 3_000)
    }
}

/** Plays the bot's response to a movement on its face, and puts the earlier mood back when it has passed. */
class ReactToMotion(
    private val face: FaceController,
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
    /** True when the bot may talk right now (no conversation, call, recording or kill switch in the way). */
    private val maySpeak: () -> Boolean,
    private val speak: (String) -> Unit,
    private val policy: MotionReactionPolicy = MotionReactionPolicy(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var restore: Job? = null
    private var before: Pair<Mood, Float>? = null
    private var shown: Mood? = null

    operator fun invoke(kind: MotionKind) {
        if (!enabled()) return
        val r = policy.respond(kind, clock())
        face.react(r.reaction, r.intensity, r.durationMs)
        r.mood?.let { showFor(it, r.moodMs) }
        r.line?.let { if (maySpeak()) speak(it) }
    }

    private fun showFor(mood: Mood, ms: Long) {
        restore?.cancel()
        val now = face.state.value
        // Keep the mood from before the first movement, unless someone else changed it since we did.
        if (before == null || now.mood != shown) before = now.mood to now.moodIntensity
        shown = mood
        face.setMood(mood)
        restore = scope.launch {
            delay(ms)
            before?.let { (m, i) -> if (face.state.value.mood == mood) face.setMood(m, i) }
            before = null; shown = null
        }
    }
}
