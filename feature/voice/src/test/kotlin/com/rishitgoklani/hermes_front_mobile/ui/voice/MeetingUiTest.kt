package com.rishitgoklani.hermes_front_mobile.ui.voice

import com.rishitgoklani.hermes_front_mobile.domain.meeting.MeetingStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class MeetingUiTest {
    @Test fun elapsedTime() { assertEquals("04:12", elapsed(252_000)); assertEquals("1:02:03", elapsed(3_723_000)) }
    @Test fun theChipSaysWhatIsHappening() {
        assertEquals("● Recording Sync  00:05  3 words", meetingLine(MeetingStatus("Sync", 0, 3), 5_000))
        assertEquals("Writing notes for Sync…", meetingLine(MeetingStatus("Sync", 0, summarising = true), 5_000))
    }
}
