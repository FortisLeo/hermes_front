package com.rishitgoklani.hermes_front_mobile.data.meeting

import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingNote
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileMeetingStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun savesNewestFirstSurvivesReopenAndDeletes() = runBlocking {
        val dir = tmp.newFolder()
        FileMeetingStore(dir).apply { save(MeetingNote("a", "old", 1)); save(MeetingNote("b", "new", 2, actions = listOf("x"))) }
        File(dir, "broken.json").writeText("{")
        val again = FileMeetingStore(dir)
        assertEquals(listOf("new", "old"), again.all().map { it.title })
        assertTrue(again.delete("a")); assertEquals(1, again.all().size)
    }
}
