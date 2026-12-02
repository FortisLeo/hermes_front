package com.rishitgoklani.hermes_front_mobile.domain.presence

import com.rishitgoklani.hermes_front_mobile.testing.FakeAuditSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hub ticks every few seconds; reading and mining the whole audit log on each tick was pure garbage. */
class RoutineLearningCacheTest {
    private val day = 86_400_000L
    private fun line(dayN: Int, tool: String = "dnd") = "${dayN * day + 22 * 3_600_000L}\t$tool\tcompleted\t{}"

    @Test fun theLogIsReadAtMostOncePerMiningInterval() = runTest {
        var now = 30 * day
        val src = FakeAuditSource(listOf(line(1), line(2), line(3)))
        val l = RoutineLearning(src, clock = { now }, hour = { 19 }, mineEveryMs = 600_000)
        assertEquals(1, l.react(Input.Tick).size)
        repeat(20) { now += 15_000; l.react(Input.Tick) }
        assertEquals(1, src.reads)
        now += 600_000; l.react(Input.Tick)
        assertEquals(2, src.reads)
    }

    @Test fun aNewRoutineInTheLogIsOfferedAfterTheNextMining() = runTest {
        var now = 30 * day
        val src = FakeAuditSource(listOf(line(1), line(2), line(3)))
        val l = RoutineLearning(src, clock = { now }, hour = { 19 }, mineEveryMs = 600_000)
        assertEquals(1, l.react(Input.Tick).size)
        src.lines = src.lines + listOf(line(1, "torch"), line(2, "torch"), line(3, "torch"))
        now += 15_000; assertTrue(l.react(Input.Tick).isEmpty())
        now += 600_000; assertEquals(1, l.react(Input.Tick).size)
    }

    @Test fun ticksOutsideTheEveningNeverReadTheLog() = runTest {
        val src = FakeAuditSource(listOf(line(1), line(2), line(3)))
        val l = RoutineLearning(src, hour = { 9 })
        repeat(10) { l.react(Input.Tick) }
        assertEquals(0, src.reads)
    }
}
