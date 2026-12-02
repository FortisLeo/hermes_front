package com.rishitgoklani.hermes_front_mobile.data.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import com.rishitgoklani.hermes_front_mobile.domain.voice.AudioFocusPort

/** Which focus changes mean "stop talking". A request to duck is for music players: speech keeps going. */
object FocusChanges {
    fun isLoss(change: Int) = change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
}

/**
 * Transient "may duck" focus, so a music app lowers its volume under the bot's voice and returns to full afterwards.
 * The bot is an assistant, so its audio is declared USAGE_ASSISTANT + CONTENT_TYPE_SPEECH (the system treats it like a voice assistant; it still follows the media volume).
 */
class AndroidAudioFocus(context: Context) : AudioFocusPort {
    private val am = context.getSystemService(AudioManager::class.java)
    private var listener: AudioManager.OnAudioFocusChangeListener? = null
    private var request: AudioFocusRequest? = null

    @Suppress("DEPRECATION")
    @Synchronized override fun request(onLost: () -> Unit): Boolean {
        abandon()
        val l = AudioManager.OnAudioFocusChangeListener { if (FocusChanges.isLoss(it)) onLost() }
        listener = l
        val result = if (Build.VERSION.SDK_INT >= 26) {
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).setOnAudioFocusChangeListener(l).build()
            request = r; am.requestAudioFocus(r)
        } else am.requestAudioFocus(l, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    @Suppress("DEPRECATION")
    @Synchronized override fun abandon() {
        if (Build.VERSION.SDK_INT >= 26) request?.let { am.abandonAudioFocusRequest(it) } else listener?.let { am.abandonAudioFocus(it) }
        request = null; listener = null
    }
}
