package com.rishitgoklani.hermes_front_mobile.domain.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicGateTest {
    /** 40 ms of 16 kHz PCM16 at the given amplitude; [tag] goes in the first sample so a test can tell chunks apart. */
    private fun chunk(amp: Int, tag: Int = 0) = ByteArray(1280).also { b -> for (i in 0 until 640) { val v = if (i == 0) tag else if (i % 2 == 0) amp else -amp; b[2 * i] = (v and 0xff).toByte(); b[2 * i + 1] = (v shr 8).toByte() } }
    private val quiet = 60       // ~0.002 of full scale
    private val loud = 6000      // ~0.18

    private fun MicGate.feedMs(amp: Int, ms: Int): List<MicGate.Output> = List(ms / 40) { feed(chunk(amp)) }

    @Test fun speechAlwaysPassesThrough() { val g = MicGate(); g.feedMs(loud, 400).forEach { assertEquals(1, it.send.size) }; assertTrue(g.isOpen) }

    @Test fun keepsSendingThroughTheHangoverSoTheServerStillHearsTheTurnEnd() {
        val g = MicGate(hangoverMs = 1200)
        g.feedMs(loud, 400)
        val out = g.feedMs(quiet, 1_120)
        assertTrue(out.all { it.send.size == 1 && !it.streamEnd }); assertTrue(g.isOpen)
    }

    @Test fun afterTheHangoverItStopsOnceAndReportsTheStreamEnd() {
        val g = MicGate(hangoverMs = 1200)
        g.feedMs(loud, 400)
        val out = g.feedMs(quiet, 3_000)
        assertEquals(1, out.count { it.streamEnd }); assertFalse(g.isOpen)
        assertEquals("nothing is uploaded while quiet", 0, out.drop(30).sumOf { it.send.size })
    }

    @Test fun theFirstSyllableIsNotLostBecausePreRollIsReleasedAheadOfIt() {
        val g = MicGate(hangoverMs = 1200, preRollMs = 450)
        g.feedMs(loud, 400); g.feedMs(quiet, 3_000)
        repeat(20) { g.feed(chunk(quiet, tag = 100 + it)) }
        val o = g.feed(chunk(loud, tag = 999))
        assertTrue(g.isOpen); assertTrue("pre-roll plus the loud chunk", o.send.size in 10..13)
        assertEquals("the loud chunk comes last", 999, (o.send.last()[0].toInt() and 0xff) or (o.send.last()[1].toInt() shl 8))
        assertTrue("pre-roll is about 450 ms, not seconds", o.send.size * 40 <= 520)
    }

    @Test fun aNoisyRoomIsLearnedAsTheFloorSoItDoesNotCountAsSpeech() {
        val g = MicGate(hangoverMs = 1200)
        val out = g.feedMs(600, 6_000)        // steady hum, ~0.018: above a fixed 0.012 threshold, but it is the room
        assertFalse("steady noise is not speech", g.isOpen); assertTrue(out.any { it.streamEnd })
    }

    @Test fun speechStandingAboveARaisedFloorStillOpensTheGate() {
        val g = MicGate(hangoverMs = 1200)
        g.feedMs(600, 6_000)
        assertTrue(g.feed(chunk(6000)).send.isNotEmpty()); assertTrue(g.isOpen)
    }

    @Test fun resetReopensTheGate() { val g = MicGate(); g.feedMs(loud, 80); g.feedMs(quiet, 3_000); assertFalse(g.isOpen); g.reset(); assertTrue(g.isOpen) }
}
