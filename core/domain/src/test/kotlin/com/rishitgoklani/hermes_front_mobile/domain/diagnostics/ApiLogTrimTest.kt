package com.rishitgoklani.hermes_front_mobile.domain.diagnostics

import com.rishitgoklani.hermes_front_mobile.domain.memory.MemoryPressure
import org.junit.Assert.assertEquals
import org.junit.Test

class ApiLogTrimTest {
    private fun filled(n: Int) = InMemoryApiLog(capacity = 300).also { log -> repeat(n) { log.record(ApiSource.Bridge, "call $it", "", "", ApiStatus.Ok) } }

    @Test fun backgroundPressureKeepsTheNewestHundred() {
        val log = filled(250); log.trim(MemoryPressure.Background)
        assertEquals(100, log.entries.value.size); assertEquals("call 249", log.entries.value.first().label)
    }

    @Test fun criticalPressureKeepsOnlyAFew() {
        val log = filled(250); log.trim(MemoryPressure.Critical)
        assertEquals(20, log.entries.value.size)
    }

    @Test fun leavingTheScreenKeepsEverything() {
        val log = filled(250); log.trim(MemoryPressure.UiHidden); log.trim(MemoryPressure.Running)
        assertEquals(250, log.entries.value.size)
    }

    @Test fun aSmallLogIsUntouched() {
        val log = filled(5); log.trim(MemoryPressure.Critical)
        assertEquals(5, log.entries.value.size)
    }
}
