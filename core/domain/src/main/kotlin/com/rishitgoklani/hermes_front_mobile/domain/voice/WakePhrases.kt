package com.rishitgoklani.hermes_front_mobile.domain.voice

/**
 * The phrases that wake the bot. The character is Lucy, so "hey lucy" comes first; "hey bot" stays as the old habit.
 * Every phrase must be words the offline Vosk model knows ("lucy" and "bot" are in its 152k-word vocabulary; an unknown word would be ignored by the grammar and the phrase would never fire).
 */
object WakePhrases {
    val DEFAULT = listOf("hey lucy", "hey bot")
    /** A phrase shorter than this is too easy to hear by accident. */
    private const val MIN_CHARS = 5

    /** Turns a stored comma- or line-separated list into clean phrases (lower case, single spaces, no duplicates). Falls back to [DEFAULT] when nothing usable is left. */
    fun parse(raw: String?): List<String> {
        val phrases = raw.orEmpty().split(',', '\n', ';').map { it.lowercase().replace(Regex("[^a-z' ]"), " ").trim().replace(Regex("\\s+"), " ") }
            .filter { it.length >= MIN_CHARS && ' ' in it }.distinct()
        return phrases.ifEmpty { DEFAULT }
    }
}
