package com.rishitgoklani.hermes_front_mobile.domain.voice

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HermesFallbackTest {
    private var now = 0L
    private var turns = 0
    private val said = mutableListOf<String>()
    private fun fallback(available: Boolean = true) = HermesFallback({ available }, { said += it }, { turns++ }) { now }

    @Test fun handsAFailedConversationToHermesAndSaysSo() = runTest {
        val f = fallback()
        assertTrue(f.takeOver(IOException("unable to resolve host")))
        assertEquals(1, turns); assertEquals(1, said.size); assertTrue(f.active)
    }

    @Test fun triesGeminiAgainSoonAfterANetworkFailureButNotAfterABadKey() = runTest {
        val f = fallback()
        f.takeOver(IOException("timed out")); now += 31_000; assertFalse(f.active)
        f.takeOver(IOException("HTTP 401 API key not valid")); now += 5 * 60_000; assertTrue(f.active)
    }

    @Test fun changedSettingsTryGeminiAtOnce() = runTest {
        val f = fallback(); f.takeOver(IOException("HTTP 401")); f.reset(); assertFalse(f.active)
    }

    @Test fun doesNothingWhenHermesIsNotSetUp() = runTest {
        val f = fallback(available = false)
        assertFalse(f.takeOver(IOException("timed out"))); assertEquals(0, turns); assertTrue(said.isEmpty()); assertFalse(f.active)
    }

    @Test fun phrasesChangedWhileRunningAreUsed() {
        var phrases = listOf("hey lucy")
        val config = VoiceLoopConfig(wakeSource = { phrases })
        phrases = listOf("hello desk")
        assertEquals(listOf("hello desk"), config.currentWakePhrases())
    }
}
