package com.rishitgoklani.hermes_front_mobile.domain.voice

import com.rishitgoklani.hermes_front_mobile.domain.RunVoiceTurn
import com.rishitgoklani.hermes_front_mobile.testing.FakeHermesGateway
import com.rishitgoklani.hermes_front_mobile.testing.FakeKeywordSpotter
import com.rishitgoklani.hermes_front_mobile.testing.FakeSpeechSynthesizer
import com.rishitgoklani.hermes_front_mobile.testing.FakeSpeechToText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PauseVoiceDuringCallsTest {
    private fun wake(scope: CoroutineScope, saved: MutableList<Boolean>): WakeController {
        val t = FakeSpeechSynthesizer()
        return WakeController(ConversationLoop(FakeKeywordSpotter(), RunVoiceTurn(FakeSpeechToText(), FakeHermesGateway(), t), t, VoiceLoopConfig()), scope, saved::add)
    }

    @Test fun aCallStopsListeningWithoutChangingTheSavedChoiceAndItResumesAfterwards() = runTest {
        val saved = mutableListOf<Boolean>(); val w = wake(backgroundScope, saved); val call = MutableStateFlow(false)
        w.start(); backgroundScope.launch { PauseVoiceDuringCalls(call, w).run() }; runCurrent()
        call.value = true; runCurrent(); assertFalse(w.enabled.value); assertEquals("only the original start was saved", listOf(true), saved)
        call.value = false; runCurrent(); assertTrue(w.enabled.value); assertEquals(listOf(true), saved)
    }

    @Test fun listeningThatWasOffStaysOffAfterACall() = runTest {
        val w = wake(backgroundScope, mutableListOf()); val call = MutableStateFlow(false)
        backgroundScope.launch { PauseVoiceDuringCalls(call, w).run() }; runCurrent()
        call.value = true; runCurrent(); call.value = false; runCurrent()
        assertFalse(w.enabled.value)
    }

    @Test fun itDoesNotResumeWhenTheKillSwitchOrSafeModeForbidsIt() = runTest {
        val w = wake(backgroundScope, mutableListOf()); val call = MutableStateFlow(false)
        w.start(); backgroundScope.launch { PauseVoiceDuringCalls(call, w, canResume = { false }).run() }; runCurrent()
        call.value = true; runCurrent(); call.value = false; runCurrent()
        assertFalse(w.enabled.value)
    }
}
