package com.rishitgoklani.hermes_front_mobile.data.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TailLinesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun returnsTheLastLinesOldestFirst() {
        val f = tmp.newFile("a.log"); f.writeText((1..100).joinToString("\n") { "line$it" } + "\n")
        assertEquals(listOf("line98", "line99", "line100"), TailLines.read(f, 3))
    }

    @Test fun aShortFileIsReturnedWhole() {
        val f = tmp.newFile("a.log"); f.writeText("a\nb\n")
        assertEquals(listOf("a", "b"), TailLines.read(f, 40))
    }

    @Test fun onlyTheByteWindowIsReadAndTheCutLineIsDropped() {
        val f = tmp.newFile("a.log"); f.writeText((1..10_000).joinToString("\n") { "line$it" } + "\n")
        val lines = TailLines.read(f, 100_000, maxBytes = 200)
        assertTrue(lines.size in 10..40); assertEquals("line10000", lines.last()); assertTrue(lines.all { it.startsWith("line") && it.length >= 5 })
    }

    @Test fun missingEmptyOrZeroCountIsEmpty() {
        assertTrue(TailLines.read(tmp.root.resolve("none"), 5).isEmpty())
        assertTrue(TailLines.read(tmp.newFile("e.log"), 5).isEmpty())
        val f = tmp.newFile("a.log"); f.writeText("x\n"); assertTrue(TailLines.read(f, 0).isEmpty())
    }

    @Test fun rotatedFileFillsTheGapBeforeTheCurrentOne() {
        val f = tmp.newFile("audit.log"); f.writeText("c1\nc2\n"); java.io.File(f.path + ".1").writeText("o1\no2\no3\n")
        assertEquals(listOf("o3", "c1", "c2"), TailLines.readRotated(f, 3))
        assertEquals(listOf("c1", "c2"), TailLines.readRotated(f, 2))
    }
}
