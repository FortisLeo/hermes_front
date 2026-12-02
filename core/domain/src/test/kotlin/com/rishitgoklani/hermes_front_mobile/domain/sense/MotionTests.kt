package com.rishitgoklani.hermes_front_mobile.domain.sense

import com.rishitgoklani.hermes_front_mobile.domain.appstate.MotionStateProvider
import com.rishitgoklani.hermes_front_mobile.domain.face.FaceController
import com.rishitgoklani.hermes_front_mobile.domain.face.Mood
import com.rishitgoklani.hermes_front_mobile.domain.face.Reaction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

@OptIn(ExperimentalCoroutinesApi::class)
class MotionTests {
    private val g = 9.81f
    private fun still(t: Long, x: Float = 0f, y: Float = 0f, z: Float = g) = AccelSample(x, y, z, t)

    /** Feeds [ms] of samples at 50 Hz and returns every recognized movement. */
    private fun MotionPipeline.run(from: Long, ms: Long, sample: (Long) -> AccelSample): List<MotionKind> =
        (from until from + ms step 20).mapNotNull { accel(sample(it)) }

    private fun shake(t: Long) = still(t, x = 12f * sin(2 * PI * 4 * t / 1000.0).toFloat())

    @Test fun recognizesShakingAndHoldsBackEverydayEvents() {
        val p = MotionPipeline(); p.run(0, 2_000) { still(it) }
        val got = p.run(2_000, 1_200) { shake(it) }
        assertTrue(got.toString(), MotionKind.Shake in got)
        assertTrue(got.toString(), got.dropWhile { it != MotionKind.Shake }.all { it == MotionKind.Shake })
    }

    @Test fun aSteadyDeskIsNeverAMovement() {
        val p = MotionPipeline()
        assertEquals(emptyList<MotionKind>(), p.run(0, 20_000) { still(it, z = g + if (it % 40 == 0L) 0.05f else -0.05f) })
    }

    @Test fun recognizesAFall() {
        val p = MotionPipeline(); p.run(0, 1_000) { still(it) }
        assertEquals(listOf(MotionKind.FreeFall), p.run(1_000, 300) { still(it, z = 0.4f) })
    }

    @Test fun aSingleLightSampleIsNotAFall() {
        val r = FreeFallRecognizer()
        assertNull(r.accel(still(0))); assertNull(r.accel(still(20, z = 0.5f))); assertNull(r.accel(still(40)))
    }

    @Test fun recognizesFaceDownThenFaceUp() {
        val r = OrientationRecognizer()
        fun hold(from: Long, z: Float, y: Float = 0f) = (from until from + 1_000 step 20).mapNotNull { r.accel(still(it, y = y, z = z)) }
        assertEquals(emptyList<MotionKind>(), hold(0, g))
        assertEquals(listOf(MotionKind.FaceDown), hold(1_000, -g))
        assertEquals(listOf(MotionKind.FaceUp), hold(2_000, g))
        assertEquals(listOf(MotionKind.UpsideDown), hold(3_000, 0f, -g))
    }

    @Test fun recognizesGentleRockingButNotOneSlowTilt() {
        val rocking = RockingRecognizer()
        val got = (0L until 8_000 step 20).mapNotNull { t -> val x = 3f * sin(2 * PI * t / 1_400.0).toFloat(); rocking.accel(still(t, x = x, z = sqrt(g * g - x * x))) }
        assertTrue(MotionKind.Rocking in got)
        val tilt = RockingRecognizer()
        assertEquals(emptyList<MotionKind>(), (0L until 8_000 step 20).mapNotNull { tilt.accel(still(it, x = if (it > 2_000) 4f else 0f, z = 9f)) })
    }

    @Test fun spinNeedsASustainedTurn() {
        val r = SpinRecognizer()
        assertNull(r.gyro(GyroSample(0f, 0f, 6f, 0))); assertNull(r.gyro(GyroSample(0f, 0f, 1f, 100)))
        assertEquals(listOf(MotionKind.Spin), (200L..900L step 50).mapNotNull { r.gyro(GyroSample(0f, 0f, 6f, it)) })
    }

    @Test fun swayFollowsATiltAndSettlesOnAStand() {
        val s = SwayTracker()
        repeat(100) { s.feed(still(it * 20L)) }
        var out = Sway.Still
        repeat(25) { out = s.feed(still(2_000 + it * 20L, x = -3f, z = 9.3f)) }
        assertTrue(out.toString(), out.leanX < -0.15f)
        repeat(2_000) { out = s.feed(still(2_500 + it * 20L, x = -3f, z = 9.3f)) }
        assertEquals(0f, out.leanX, 0f)
    }

    @Test fun swayIsGivenInScreenCoordinates() {
        fun leaning(rotation: Int): Sway { val s = SwayTracker(); repeat(50) { s.feed(still(it * 20L), rotation) }; var o = Sway.Still; repeat(25) { o = s.feed(still(1_000 + it * 20L, y = 3f, z = 9.3f), rotation) }; return o }
        assertTrue(leaning(0).leanY > 0.15f); assertTrue(leaning(90).leanX < -0.15f); assertTrue(leaning(270).leanX > 0.15f); assertTrue(leaning(180).leanY < -0.15f)
    }

    @Test fun repeatedShakingGoesFromDizzyToAngry() {
        val p = MotionReactionPolicy()
        assertEquals(Reaction.Dizzy, p.respond(MotionKind.Shake, 0).reaction)
        assertEquals(Reaction.Dizzy, p.respond(MotionKind.Shake, 3_000).reaction)
        assertEquals(Mood.Angry, p.respond(MotionKind.Shake, 6_000).mood)
        assertEquals(Reaction.Dizzy, p.respond(MotionKind.Shake, 120_000).reaction)
    }

    @Test fun spokenLinesAreRationed() {
        val p = MotionReactionPolicy()
        assertNotNull(p.respond(MotionKind.FreeFall, 0).line)
        assertNull(p.respond(MotionKind.UpsideDown, 5_000).line)
        assertNotNull(p.respond(MotionKind.FreeFall, 30_000).line)
    }

    @Test fun moodLingersThenTheEarlierMoodReturns() = runTest {
        val face = FaceController(backgroundScope); face.setMood(Mood.Proud)
        val react = ReactToMotion(face, backgroundScope, { true }, { true }, {}, clock = { testScheduler.currentTime })
        react(MotionKind.FaceDown); assertEquals(Mood.Sleepy, face.state.value.mood)
        react(MotionKind.FreeFall); assertEquals(Mood.Scared, face.state.value.mood)
        advanceTimeBy(7_000); runCurrent()
        assertEquals(Mood.Proud, face.state.value.mood)
    }

    @Test fun aMoodSetBySomeoneElseIsNotOverwritten() = runTest {
        val face = FaceController(backgroundScope)
        val react = ReactToMotion(face, backgroundScope, { true }, { true }, {})
        react(MotionKind.FreeFall); face.setMood(Mood.Love); advanceTimeBy(7_000); runCurrent()
        assertEquals(Mood.Love, face.state.value.mood)
    }

    @Test fun staysQuietWhenItMayNotSpeakAndDoesNothingWhenOff() = runTest {
        val said = mutableListOf<String>(); var on = true
        val face = FaceController(backgroundScope)
        ReactToMotion(face, backgroundScope, { on }, { false }, { said += it })(MotionKind.FreeFall)
        assertEquals(emptyList<String>(), said)
        on = false; face.setMood(Mood.Neutral)
        ReactToMotion(face, backgroundScope, { on }, { true }, { said += it })(MotionKind.UpsideDown)
        assertEquals(Mood.Neutral, face.state.value.mood); assertEquals(emptyList<String>(), said)
    }

    @Test fun appStateListsRecentMovementsAndTellsOnlyFreshOnes() = runTest {
        val log = MotionLog(); log.sensors = MotionSensors(accelerometer = true)
        var now = 10_000L
        val provider = MotionStateProvider(log, { true }) { now }
        log.add(MotionKind.Shake, 9_000)
        assertEquals("The user just shook the phone, with you in it.", provider.changes.first())
        assertEquals("Shake", (provider.snapshot()["recent"]!!.jsonArray[0] as kotlinx.serialization.json.JsonObject)["movement"]!!.jsonPrimitive.content)
        now = 60_000
        assertNull(withTimeoutOrNull(100) { provider.changes.first() })
    }
}
