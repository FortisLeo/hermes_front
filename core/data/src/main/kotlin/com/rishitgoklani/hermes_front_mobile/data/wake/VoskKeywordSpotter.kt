package com.rishitgoklani.hermes_front_mobile.data.wake

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.rishitgoklani.hermes_front_mobile.domain.meeting.ContinuousTranscriber
import com.rishitgoklani.hermes_front_mobile.domain.memory.IdleResource
import com.rishitgoklani.hermes_front_mobile.domain.memory.MemoryPressure
import com.rishitgoklani.hermes_front_mobile.domain.memory.TrimPolicy
import com.rishitgoklani.hermes_front_mobile.domain.memory.Trimmable
import com.rishitgoklani.hermes_front_mobile.domain.voice.KeywordSpotter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import org.vosk.Model
import org.vosk.Recognizer
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * Offline keyword spotting with Vosk (Apache-2.0): restricted grammar, 16 kHz mono mic stream, releases the mic on completion.
 * One instance is shared by every voice loop, so the model (tens of MB of native memory) is loaded once; it is freed when the app is
 * pushed to the background while nothing is listening ([trim]) and reloaded on the next [listen].
 */
class VoskKeywordSpotter(private val models: ModelStore, scope: CoroutineScope) : KeywordSpotter, ContinuousTranscriber, Trimmable {
    private val model = IdleResource<Model>(scope, closeOn = { TrimPolicy.releaseWakeModel(it, wakeListening = false) }) { Model(models.ensure().path) }   // never closed while a listen() is running

    override fun trim(pressure: MemoryPressure) = model.trim(pressure)

    @SuppressLint("MissingPermission")
    override fun listen(keywords: List<String>): Flow<String> = flow {
        model.use { m ->
            val rate = 16_000
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8000))
            if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); throw IOException("microphone unavailable") }
            val recognizer = Recognizer(m, rate.toFloat(), KeywordMatcher.grammar(keywords))
            try {
                record.startRecording()
                val buf = ByteArray(4000)
                while (coroutineContext.isActive) {
                    val n = record.read(buf, 0, buf.size)
                    if (n < 0) throw IOException("microphone read failed ($n)")
                    val result = if (recognizer.acceptWaveForm(buf, n)) recognizer.result else recognizer.partialResult
                    val heard = KeywordMatcher.match(KeywordMatcher.textOf(result), keywords)
                    if (heard != null) { emit(heard); return@use }
                }
            } finally {
                runCatching { record.stop() }; record.release(); recognizer.close()
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Free speech (no grammar) from the same loaded model, one finished phrase at a time, for meeting notes. */
    @SuppressLint("MissingPermission")
    override fun phrases(): Flow<String> = flow {
        model.use { m ->
            val rate = 16_000
            val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 32_000))
            if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); throw IOException("microphone unavailable") }
            val recognizer = Recognizer(m, rate.toFloat())
            try {
                record.startRecording()
                val buf = ByteArray(8000)
                while (coroutineContext.isActive) {
                    val n = record.read(buf, 0, buf.size)
                    if (n < 0) throw IOException("microphone read failed ($n)")
                    if (recognizer.acceptWaveForm(buf, n)) KeywordMatcher.textOf(recognizer.result).takeIf { it.isNotBlank() }?.let { emit(it) }
                }
            } finally {
                runCatching { record.stop() }; record.release(); recognizer.close()
            }
        }
    }.flowOn(Dispatchers.IO)
}
