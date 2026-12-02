package com.rishitgoklani.hermes_front_mobile.engine.vrm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionInfluenceTest {
    @Test fun aStillPhoneDoesNothing() {
        val m = MotionInfluence.of(0f, 0f, 0f, 0f, 0f)
        assertEquals(0f, m.roll, 0f); assertEquals(0f, m.forceX, 0f); assertEquals(0f, m.forceY, 0f)
    }

    @Test fun droppingTheRightSideLeansTheBodyBackAndSwingsHairRight() {
        val m = MotionInfluence.of(-0.4f, 0f, 0f, 0f, 0f)
        assertTrue(m.roll > 0f); assertTrue(m.forceX > 0f)
    }

    @Test fun hairLagsBehindAJolt() {
        val m = MotionInfluence.of(0f, 0f, 0f, 1f, 0f)
        assertTrue(m.forceY < 0f)
    }

    @Test fun aViewFromBehindMirrorsSideways() {
        val front = MotionInfluence.of(-0.4f, 0f, 0f, 0f, 0f, 1f); val back = MotionInfluence.of(-0.4f, 0f, 0f, 0f, 0f, -1f)
        assertEquals(front.roll, -back.roll, 1e-6f); assertEquals(front.forceX, -back.forceX, 1e-6f)
    }

    @Test fun wildMovementsAreClamped() {
        val m = MotionInfluence.of(-9f, 0f, -9f, -9f, 9f)
        assertTrue(m.roll <= 0.3f); assertTrue(m.forceX <= 1.5f); assertTrue(m.forceY <= 1.5f); assertTrue(m.pitch <= 0.3f)
    }
}
