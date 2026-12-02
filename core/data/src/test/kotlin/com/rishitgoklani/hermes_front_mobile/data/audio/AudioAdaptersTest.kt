package com.rishitgoklani.hermes_front_mobile.data.audio

import android.media.AudioManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioAdaptersTest {
    @Test fun ringingCallsAndVoipCallsCountAsACall() { assertTrue(CallModes.isCall(AudioManager.MODE_RINGTONE)); assertTrue(CallModes.isCall(AudioManager.MODE_IN_CALL)); assertTrue(CallModes.isCall(AudioManager.MODE_IN_COMMUNICATION)) }
    @Test fun normalAudioIsNotACall() { assertFalse(CallModes.isCall(AudioManager.MODE_NORMAL)); assertFalse(CallModes.isCall(AudioManager.MODE_CURRENT)) }
    @Test fun lossStopsTheBotButDuckingDoesNot() {
        assertTrue(FocusChanges.isLoss(AudioManager.AUDIOFOCUS_LOSS)); assertTrue(FocusChanges.isLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT))
        assertFalse(FocusChanges.isLoss(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)); assertFalse(FocusChanges.isLoss(AudioManager.AUDIOFOCUS_GAIN))
    }
}
