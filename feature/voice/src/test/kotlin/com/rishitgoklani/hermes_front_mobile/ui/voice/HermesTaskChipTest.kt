package com.rishitgoklani.hermes_front_mobile.ui.voice

import com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesTask
import com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HermesTaskChipTest {
    private fun task(id: String, status: TaskStatus) = HermesTask(id, "order tea", status)

    @Test fun showsTheNewestActiveTask() =
        assertEquals("b", chipTask(listOf(task("a", TaskStatus.Running), task("b", TaskStatus.NeedsUser), task("c", TaskStatus.Done)))?.id)

    @Test fun hiddenWhenNothingIsActive() = assertNull(chipTask(listOf(task("a", TaskStatus.Cancelled), task("b", TaskStatus.Failed))))
}
