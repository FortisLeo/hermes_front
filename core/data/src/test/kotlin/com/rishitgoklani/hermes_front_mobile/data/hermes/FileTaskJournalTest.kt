package com.rishitgoklani.hermes_front_mobile.data.hermes

import com.rishitgoklani.hermes_front_mobile.domain.hermes.OpenTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileTaskJournalTest {
    @get:Rule val dir = TemporaryFolder()
    private fun file() = File(dir.root, "tasks.json")

    @Test fun openTasksSurviveANewInstanceAndAnEmptyListRemovesTheFile() {
        val open = listOf(OpenTask("a1", "order \"mugs\"", 5L), OpenTask("b2", "research", 9L))
        FileTaskJournal(file()).save(open)
        assertEquals(open, FileTaskJournal(file()).load())
        FileTaskJournal(file()).save(emptyList()); assertFalse(file().exists())
    }

    @Test fun aMissingOrDamagedFileReadsAsNothingOpen() {
        assertEquals(emptyList<OpenTask>(), FileTaskJournal(file()).load())
        file().writeText("[{\"id\":"); assertEquals(emptyList<OpenTask>(), FileTaskJournal(file()).load())
    }
}
