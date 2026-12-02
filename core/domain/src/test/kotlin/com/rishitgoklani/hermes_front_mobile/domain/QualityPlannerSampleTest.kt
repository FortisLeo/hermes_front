package com.rishitgoklani.hermes_front_mobile.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityPlannerSampleTest {
    @Test fun aFiftyMegapixelFrameIsSubsampledForAChatPicture() {
        assertEquals(4, QualityPlanner.sampleSize(8160, 6144, 1024))
        assertEquals(8, QualityPlanner.sampleSize(8160, 6144, 1000))
    }

    @Test fun theDecodedLongSideNeverDropsBelowTheTarget() {
        for (w in listOf(640, 1024, 1920, 4000, 4080, 8160)) for (t in listOf(320, 1024, 2048)) {
            val s = QualityPlanner.sampleSize(w, w * 3 / 4, t)
            assertTrue("w=$w t=$t s=$s", w / s >= t || s == 1)
            assertTrue("w=$w t=$t s=$s not the largest", w / (s * 2) < t)
        }
    }

    @Test fun smallOrBrokenInputIsDecodedAsIs() {
        assertEquals(1, QualityPlanner.sampleSize(800, 600, 1024)); assertEquals(1, QualityPlanner.sampleSize(0, 0, 1024)); assertEquals(1, QualityPlanner.sampleSize(4000, 3000, 0))
    }

    @Test fun portraitFramesUseTheLongSideToo() = assertEquals(QualityPlanner.sampleSize(4000, 3000, 1024), QualityPlanner.sampleSize(3000, 4000, 1024))
}
