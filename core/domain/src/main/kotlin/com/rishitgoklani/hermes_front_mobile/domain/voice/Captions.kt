package com.rishitgoklani.hermes_front_mobile.domain.voice

import com.rishitgoklani.hermes_front_mobile.domain.VoiceEvent

/** What the subtitles show: the user's words and the bot's words. [stamp] changes on every update so the UI can restart its fade timer. */
data class CaptionState(val you: String = "", val bot: String = "", val stamp: Long = 0) {
    val isEmpty: Boolean get() = you.isEmpty() && bot.isEmpty()
}

/** Pure reducer from voice events (either backend) to [CaptionState]. A new user utterance replaces the bot's old line; the bot's reply grows word by word. */
object Captions {
    /** Subtitles are short: only the end of a long line is kept, cut at a word. */
    const val MAX_CHARS = 140

    fun reduce(s: CaptionState, e: VoiceEvent): CaptionState = when (e) {
        is VoiceEvent.Partial -> startUser(s, e.text)
        is VoiceEvent.Heard -> startUser(s, e.text)
        is VoiceEvent.ReplyDelta -> s.copy(bot = tail(s.bot + e.text), stamp = s.stamp + 1)
        else -> s
    }

    private fun startUser(s: CaptionState, text: String): CaptionState {
        val t = text.trim(); if (t.isEmpty()) return s
        // The bot's line belongs to the previous exchange once the user speaks again.
        return CaptionState(you = tail(t), bot = if (t == s.you) s.bot else "", stamp = s.stamp + 1)
    }

    /** The last [max] characters, starting at a word boundary, with an ellipsis when something was cut. */
    fun tail(text: String, max: Int = MAX_CHARS): String {
        val t = text.trimStart()   // the end is kept as is: a streamed reply arrives in pieces whose spaces matter
        if (t.length <= max) return t
        val cut = t.takeLast(max); val space = cut.indexOf(' ')
        return "…" + (if (space in 0..20) cut.substring(space + 1) else cut)
    }
}
