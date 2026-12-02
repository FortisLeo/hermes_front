package com.rishitgoklani.hermes_front_mobile.domain.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class WakePhrasesTest {
    @Test fun defaultsToTheCharactersNameThenTheOldPhrase() = assertEquals(listOf("hey lucy", "hey bot"), VoiceLoopConfig().wakePhrases)
    @Test fun parsesACommaSeparatedListCleanly() = assertEquals(listOf("hey lucy", "ok robo"), WakePhrases.parse("  Hey   LUCY, ok robo ,hey lucy"))
    @Test fun dropsSingleWordsAndJunkAndFallsBackToTheDefaults() {
        assertEquals(WakePhrases.DEFAULT, WakePhrases.parse("lucy, ,12345"))
        assertEquals(WakePhrases.DEFAULT, WakePhrases.parse(null))
    }
    @Test fun punctuationAndDigitsAreStrippedSoTheGrammarOnlyGetsWords() = assertEquals(listOf("hey lucy"), WakePhrases.parse("Hey Lucy! 2"))
}
