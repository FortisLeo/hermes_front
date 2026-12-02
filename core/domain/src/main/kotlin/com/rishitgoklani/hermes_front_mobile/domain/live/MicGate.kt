package com.rishitgoklani.hermes_front_mobile.domain.live

/**
 * Stops uploading microphone audio while nobody is talking, which saves tokens, battery and bandwidth.
 * It keeps sending for [hangoverMs] after the last speech (so the server's own voice-activity detection still sees the silence that ends a turn), then reports one
 * [Output.streamEnd] and goes quiet. While quiet it remembers the last [preRollMs] of audio and releases it ahead of the first loud chunk, so no first syllable is lost.
 * "Loud" is relative: an adaptive noise floor follows the room (it drops quickly, rises slowly) and speech must stand [RATIO] times above it.
 * Pure and clock-free: time is measured from the amount of audio fed.
 */
class MicGate(private val hangoverMs: Int = 1_200, private val preRollMs: Int = 450, private val sampleRate: Int = 16_000) {
    /** [send] is what to upload now, in order; [streamEnd] means the microphone just went quiet. */
    data class Output(val send: List<ByteArray>, val streamEnd: Boolean = false)

    private var floor = INITIAL_FLOOR
    private var open = true
    private var quietMs = 0
    private val preRoll = ArrayDeque<ByteArray>()
    private var preRollHeldMs = 0

    val isOpen: Boolean get() = open

    fun feed(chunk: ByteArray): Output {
        val ms = chunk.size / 2 * 1000 / sampleRate
        val rms = PcmLevel.rms(chunk)
        val speech = rms > maxOf(floor * RATIO, MIN_SPEECH)
        // The floor learns only from what is not speech, so a long sentence cannot raise it.
        if (!speech) floor = if (rms < floor) floor * 0.8f + rms * 0.2f else floor + (rms - floor) * 0.02f
        floor = floor.coerceIn(MIN_FLOOR, MAX_FLOOR)
        if (open) {
            quietMs = if (speech) 0 else quietMs + ms
            if (quietMs < hangoverMs) return Output(listOf(chunk))
            open = false; preRoll.clear(); preRollHeldMs = 0; hold(chunk, ms)
            return Output(emptyList(), streamEnd = true)
        }
        if (speech) { open = true; quietMs = 0; val out = preRoll.toList() + chunk; preRoll.clear(); preRollHeldMs = 0; return Output(out) }
        hold(chunk, ms)
        return Output(emptyList())
    }

    private fun hold(chunk: ByteArray, ms: Int) {
        preRoll.addLast(chunk); preRollHeldMs += ms
        while (preRollHeldMs > preRollMs && preRoll.size > 1) { val d = preRoll.removeFirst(); preRollHeldMs -= d.size / 2 * 1000 / sampleRate }
    }

    /** Back to open (a new session, or the microphone was reopened). */
    fun reset() { open = true; quietMs = 0; preRoll.clear(); preRollHeldMs = 0 }

    companion object {
        const val RATIO = 3f
        const val MIN_SPEECH = 0.012f
        private const val INITIAL_FLOOR = 0.008f
        private const val MIN_FLOOR = 0.001f
        private const val MAX_FLOOR = 0.05f
    }
}
