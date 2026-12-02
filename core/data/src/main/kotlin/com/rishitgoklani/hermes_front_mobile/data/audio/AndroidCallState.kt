package com.rishitgoklani.hermes_front_mobile.data.audio

import android.content.Context
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The audio modes that mean someone else is on a call: ringing, a phone call, or another app's voice/video call. Needs no permission. */
object CallModes {
    fun isCall(mode: Int) = mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION
}

/** True while the phone is ringing or in a call. Android 12+ pushes mode changes; older versions are polled every [pollMs]. */
class AndroidCallState(context: Context, scope: CoroutineScope, pollMs: Long = 2_000) {
    private val am = context.getSystemService(AudioManager::class.java)
    private val _inCall = MutableStateFlow(CallModes.isCall(am.mode))
    val inCall: StateFlow<Boolean> = _inCall

    init {
        if (Build.VERSION.SDK_INT >= 31) am.addOnModeChangedListener(context.mainExecutor) { _inCall.value = CallModes.isCall(it) }
        else scope.launch { while (true) { _inCall.value = CallModes.isCall(am.mode); delay(pollMs) } }
    }
}
