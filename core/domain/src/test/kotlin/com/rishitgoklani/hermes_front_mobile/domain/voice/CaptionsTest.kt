package com.rishitgoklani.hermes_front_mobile.domain.voice

import com.rishitgoklani.hermes_front_mobile.domain.BotState
import com.rishitgoklani.hermes_front_mobile.domain.VoiceEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionsTest {
    private fun run(vararg e: VoiceEvent) = e.fold(CaptionState()) { s, v -> Captions.reduce(s, v) }

    @Test fun partialsFollowTheUserAndHeardSettlesIt() = assertEquals("what time is it", run(VoiceEvent.Partial("what"), VoiceEvent.Partial("what time"), VoiceEvent.Heard("what time is it")).you)

    @Test fun theBotsReplyGrowsDeltaByDelta() = assertEquals("It is noon.", run(VoiceEvent.Heard("time"), VoiceEvent.ReplyDelta("It is "), VoiceEvent.ReplyDelta("noon.")).bot)

    @Test fun aNewQuestionClearsTheOldAnswer() { val s = run(VoiceEvent.Heard("hi"), VoiceEvent.ReplyDelta("Hello!"), VoiceEvent.Partial("and")); assertEquals("and", s.you); assertEquals("", s.bot) }

    @Test fun settlingTheSameUtteranceKeepsTheReplyAlreadyShown() { val s = run(VoiceEvent.Partial("hi"), VoiceEvent.ReplyDelta("Hello!"), VoiceEvent.Heard("hi")); assertEquals("Hello!", s.bot) }

    @Test fun otherEventsAndBlankTextChangeNothing() { val s = run(VoiceEvent.Heard("hi")); assertEquals(s, Captions.reduce(s, VoiceEvent.State(BotState.Speaking))); assertEquals(s, Captions.reduce(s, VoiceEvent.Partial("  "))) }

    @Test fun longLinesKeepTheEndAtAWordBoundary() {
        val long = (1..60).joinToString(" ") { "word$it" }
        val t = Captions.tail(long)
        assertTrue(t.length <= Captions.MAX_CHARS + 1); assertTrue(t.startsWith("…word")); assertTrue(t.endsWith("word60"))
    }

    @Test fun everyUpdateChangesTheStampSoTheFadeRestarts() = assertTrue(run(VoiceEvent.Heard("a")).stamp != run(VoiceEvent.Heard("a"), VoiceEvent.ReplyDelta("b")).stamp)
}
