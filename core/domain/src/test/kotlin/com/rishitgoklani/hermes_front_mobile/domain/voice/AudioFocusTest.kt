package com.rishitgoklani.hermes_front_mobile.domain.voice

import com.rishitgoklani.hermes_front_mobile.testing.FakeAudioFocus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioFocusTest {
    @Test fun focusIsHeldOnlyWhileTheBotSpeaks() {
        val f = FakeAudioFocus(); val s = SpeechFocus(f) {}
        s.onSpeaking(true); s.onSpeaking(true); assertEquals(1, f.requests)
        s.onSpeaking(false); s.onSpeaking(false); assertEquals(1, f.abandons)
    }

    @Test fun aRefusedRequestStopsTheSpeechAtOnce() {
        var lost = 0; val s = SpeechFocus(FakeAudioFocus(grant = false)) { lost++ }
        s.onSpeaking(true); assertEquals(1, lost)
    }

    @Test fun losingFocusMidSentenceStopsTheSpeechOnce() {
        var lost = 0; val f = FakeAudioFocus(); val s = SpeechFocus(f) { lost++ }
        s.onSpeaking(true); f.lose(); f.lose(); assertEquals(1, lost); assertEquals(1, f.abandons)
        s.onSpeaking(false); assertEquals("already let go", 1, f.abandons)
    }

    @Test fun bindFollowsAFlowOfSpeaking() = runTest {
        val f = FakeAudioFocus(); val speaking = MutableStateFlow(false)
        SpeechFocus(f) {}.bind(backgroundScope, speaking); runCurrent()
        speaking.value = true; runCurrent(); assertEquals(1, f.requests)
        speaking.value = false; runCurrent(); assertEquals(1, f.abandons)
    }
}
