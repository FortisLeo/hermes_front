package com.rishitgoklani.hermes_front_mobile.domain.memory

import com.rishitgoklani.hermes_front_mobile.testing.RecordingTrimmable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTrimTest {
    @Test fun androidLevelsMapOntoPressureMildestFirst() {
        assertNull(MemoryPressure.fromTrimLevel(0))
        assertEquals(MemoryPressure.Running, MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_RUNNING_MODERATE))
        assertEquals(MemoryPressure.Background, MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_RUNNING_LOW))
        assertEquals(MemoryPressure.Critical, MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(MemoryPressure.UiHidden, MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(MemoryPressure.Background, MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_BACKGROUND))
        assertEquals(MemoryPressure.Critical, MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_MODERATE))
        assertEquals(MemoryPressure.Critical, MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_COMPLETE))
    }

    @Test fun theTwoLevelsAndroid14StillSendsReachTheCaches() {
        // Android 14+ only delivers UI_HIDDEN and BACKGROUND: screen caches and idle clients must go on the first, the wake model on the second.
        val hidden = MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_UI_HIDDEN)!!
        val background = MemoryPressure.fromTrimLevel(MemoryPressure.TRIM_MEMORY_BACKGROUND)!!
        assertTrue(TrimPolicy.dropScreenCaches(hidden)); assertTrue(TrimPolicy.closeIdleClients(hidden))
        assertFalse(TrimPolicy.releaseWakeModel(hidden, wakeListening = false)); assertTrue(TrimPolicy.releaseWakeModel(background, wakeListening = false))
    }

    @Test fun theWakeModelStaysWhileTheWakeWordIsOn() {
        MemoryPressure.entries.forEach { assertFalse(TrimPolicy.releaseWakeModel(it, wakeListening = true)) }
    }

    @Test fun nothingIsDroppedWhileTheAppIsInFrontAndMerelyBusy() {
        assertFalse(TrimPolicy.dropScreenCaches(MemoryPressure.Running)); assertFalse(TrimPolicy.closeIdleClients(MemoryPressure.Running))
        assertNull(TrimPolicy.apiLogKeep(MemoryPressure.Running)); assertNull(TrimPolicy.apiLogKeep(MemoryPressure.UiHidden))
    }

    @Test fun apiLogKeepsFewerEntriesAsPressureRises() {
        val bg = TrimPolicy.apiLogKeep(MemoryPressure.Background)!!; val crit = TrimPolicy.apiLogKeep(MemoryPressure.Critical)!!
        assertTrue(crit < bg)
    }

    @Test fun trimmerFansOutToEveryTargetAndSurvivesAFailingOne() {
        val errors = mutableListOf<String>()
        val trimmer = MemoryTrimmer { name, _ -> errors += name }
        val a = RecordingTrimmable(); val b = RecordingTrimmable()
        trimmer.register("a", a); trimmer.register("boom") { error("no") }; trimmer.register("b", b)
        trimmer.onTrimLevel(MemoryPressure.TRIM_MEMORY_BACKGROUND)
        assertEquals(listOf(MemoryPressure.Background), a.seen); assertEquals(listOf(MemoryPressure.Background), b.seen); assertEquals(listOf("boom"), errors)
        assertEquals(listOf("a", "boom", "b"), trimmer.names)
    }

    @Test fun levelsBelowTheFirstThresholdReachNobody() {
        val t = RecordingTrimmable(); val trimmer = MemoryTrimmer().also { it.register("t", t) }
        trimmer.onTrimLevel(1)
        assertTrue(t.seen.isEmpty())
    }
}
