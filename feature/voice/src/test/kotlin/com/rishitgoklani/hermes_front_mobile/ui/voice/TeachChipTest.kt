package com.rishitgoklani.hermes_front_mobile.ui.voice

import com.rishitgoklani.hermes_front_mobile.domain.macro.Lesson
import org.junit.Assert.assertEquals
import org.junit.Test

class TeachChipTest {
    @Test fun saysHowMuchWasLearnedAndWhatWasLeftOut() =
        assertEquals("Learning \"train\": 0 steps\nA password or code was typed and not recorded.", lessonSummary(Lesson("train", notes = listOf("A password or code was typed and not recorded."))))
}
