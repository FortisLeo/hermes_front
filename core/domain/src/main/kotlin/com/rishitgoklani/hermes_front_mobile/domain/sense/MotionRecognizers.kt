package com.rishitgoklani.hermes_front_mobile.domain.sense

import kotlin.math.abs
import kotlin.math.sqrt

/** Angular speed in rad/s around the device axes. Only phones with a gyroscope deliver these. */
data class GyroSample(val x: Float, val y: Float, val z: Float, val tMs: Long) {
    val speed get() = sqrt(x * x + y * y + z * z)
}

/** Recognizes one kind of movement from the sensor streams. Add a movement by adding a recognizer to [MotionPipeline]. */
interface MotionRecognizer {
    fun accel(s: AccelSample): MotionKind? = null
    fun gyro(s: GyroSample): MotionKind? = null
}

/** Slowly follows gravity so that what is left over is the phone's own acceleration. Independent of the sample rate. */
class GravityFilter(private val timeConstantMs: Float = 250f) {
    private var last: Long? = null
    val gravity = FloatArray(3)
    val linear = FloatArray(3)

    fun feed(s: AccelSample) {
        val prev = last
        last = s.tMs
        if (prev == null || s.tMs - prev > 2_000) {
            gravity[0] = s.x; gravity[1] = s.y; gravity[2] = s.z; linear.fill(0f); return
        }
        val dt = (s.tMs - prev).coerceAtLeast(1).toFloat()
        val a = dt / (timeConstantMs + dt)
        gravity[0] += (s.x - gravity[0]) * a; gravity[1] += (s.y - gravity[1]) * a; gravity[2] += (s.z - gravity[2]) * a
        linear[0] = s.x - gravity[0]; linear[1] = s.y - gravity[1]; linear[2] = s.z - gravity[2]
    }
}

/** Hard back-and-forth: at least [reversals] direction changes of a strong acceleration within [windowMs]. */
class ShakeRecognizer(private val threshold: Float = 6f, private val reversals: Int = 3, private val windowMs: Long = 900, private val cooldownMs: Long = 1500) : MotionRecognizer {
    private val filter = GravityFilter()
    private var lastStrong: FloatArray? = null
    private val turns = ArrayDeque<Long>()
    private var firedAt: Long? = null

    override fun accel(s: AccelSample): MotionKind? {
        filter.feed(s)
        val l = filter.linear
        if (sqrt(l[0] * l[0] + l[1] * l[1] + l[2] * l[2]) < threshold) return null
        val p = lastStrong
        lastStrong = l.copyOf()
        if (p == null || p[0] * l[0] + p[1] * l[1] + p[2] * l[2] >= 0f) return null
        turns.addLast(s.tMs)
        while (turns.isNotEmpty() && s.tMs - turns.first() > windowMs) turns.removeFirst()
        if (turns.size < reversals || firedAt?.let { s.tMs - it < cooldownMs } == true) return null
        turns.clear(); firedAt = s.tMs
        return MotionKind.Shake
    }
}

/** Weightlessness: the phone was dropped or tossed. 120 ms is roughly a 7 cm fall. */
class FreeFallRecognizer(private val below: Float = 3f, private val forMs: Long = 120) : MotionRecognizer {
    private var since: Long? = null
    private var fired = false

    override fun accel(s: AccelSample): MotionKind? {
        if (s.magnitude >= below) { since = null; fired = false; return null }
        val start = since ?: s.tMs.also { since = it }
        if (fired || s.tMs - start < forMs) return null
        fired = true
        return MotionKind.FreeFall
    }
}

/** Screen turned to the table and back, or the phone held upside down. */
class OrientationRecognizer(private val holdMs: Long = 700) : MotionRecognizer {
    private enum class Pose { Normal, Down, Inverted }

    private var pose = Pose.Normal
    private var candidate = Pose.Normal
    private var since = 0L

    override fun accel(s: AccelSample): MotionKind? {
        if (abs(s.magnitude - 9.81f) > 2f) return null
        val now = when {
            s.z < -8f -> Pose.Down
            s.y < -8f -> Pose.Inverted
            s.z > -4f && s.y > -4f -> Pose.Normal
            else -> return null
        }
        if (now != candidate) { candidate = now; since = s.tMs }
        if (now == pose || s.tMs - since < holdMs) return null
        val from = pose
        pose = now
        return when (now) {
            Pose.Down -> MotionKind.FaceDown
            Pose.Inverted -> MotionKind.UpsideDown
            Pose.Normal -> if (from == Pose.Down) MotionKind.FaceUp else null
        }
    }
}

/** Gentle side-to-side swaying, like rocking a cradle: several slow swings in a row, never a hard one. */
class RockingRecognizer(private val minSwing: Float = 1.2f, private val maxSwing: Float = 6f, private val swings: Int = 4, private val cooldownMs: Long = 8_000) : MotionRecognizer {
    private val rest = GravityFilter(timeConstantMs = 2_500f)
    private val smooth = GravityFilter(timeConstantMs = 80f)
    private var side = 0
    private var turnedAt = 0L
    private var count = 0
    private var firedAt: Long? = null

    override fun accel(s: AccelSample): MotionKind? {
        rest.feed(s); smooth.feed(s)
        val offset = smooth.gravity[0] - rest.gravity[0]
        if (abs(offset) > maxSwing || abs(s.magnitude - 9.81f) > 4f) { count = 0; return null }
        val now = if (offset > minSwing) 1 else if (offset < -minSwing) -1 else return null
        if (now == side) return null
        val gap = s.tMs - turnedAt
        count = if (side != 0 && gap in 350..1_800) count + 1 else 1
        side = now; turnedAt = s.tMs
        if (count < swings || firedAt?.let { s.tMs - it < cooldownMs } == true) return null
        count = 0; firedAt = s.tMs
        return MotionKind.Rocking
    }
}

/** A fast sustained turn. Needs a gyroscope; phones without one never report it. */
class SpinRecognizer(private val radPerSec: Float = 4f, private val forMs: Long = 300, private val cooldownMs: Long = 2_000) : MotionRecognizer {
    private var since: Long? = null
    private var firedAt: Long? = null

    override fun gyro(s: GyroSample): MotionKind? {
        if (s.speed < radPerSec) { since = null; return null }
        val start = since ?: s.tMs.also { since = it }
        if (s.tMs - start < forMs || firedAt?.let { s.tMs - it < cooldownMs } == true) return null
        firedAt = s.tMs
        return MotionKind.Spin
    }
}

/** The everyday desk events (pick up, knock, tilt, put down). */
class DeskMotionRecognizer(private val detector: MotionDetector = MotionDetector()) : MotionRecognizer {
    override fun accel(s: AccelSample): MotionKind? = detector.feed(s)
}

/**
 * Runs every recognizer on the same streams and keeps the most telling result. After a violent movement the everyday
 * events it also looks like (pick up, knock, tilt) are held back for [quietAfterViolentMs].
 */
class MotionPipeline(
    private val recognizers: List<MotionRecognizer> = listOf(
        FreeFallRecognizer(), ShakeRecognizer(), SpinRecognizer(), OrientationRecognizer(), RockingRecognizer(), DeskMotionRecognizer(),
    ),
    private val quietAfterViolentMs: Long = 1_500,
) {
    private var quietUntil = Long.MIN_VALUE
    private val violent = setOf(MotionKind.FreeFall, MotionKind.Shake, MotionKind.Spin)
    private val everyday = setOf(MotionKind.PickUp, MotionKind.Knock, MotionKind.Tilt, MotionKind.PutDown)

    fun accel(s: AccelSample): MotionKind? = pick(s.tMs, recognizers.mapNotNull { it.accel(s) })
    fun gyro(s: GyroSample): MotionKind? = pick(s.tMs, recognizers.mapNotNull { it.gyro(s) })

    /** Recognizers are listed by priority, so the first result wins. */
    private fun pick(t: Long, found: List<MotionKind>): MotionKind? {
        val kind = found.firstOrNull { it !in everyday || t >= quietUntil } ?: return null
        if (kind in violent) quietUntil = t + quietAfterViolentMs
        return kind
    }
}
