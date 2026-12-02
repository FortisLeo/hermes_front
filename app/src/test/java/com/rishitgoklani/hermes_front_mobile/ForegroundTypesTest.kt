package com.rishitgoklani.hermes_front_mobile

import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundTypesTest {
    @Test fun withTheMicrophonePermissionBothTypesAreRequested() = assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, ForegroundTypes.types(true))
    @Test fun withoutItOnlySpecialUseIsRequested() = assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, ForegroundTypes.types(false))
    @Test fun aRefusedMicrophoneTypeWhileListeningIsWantedNeedsAReArmTap() = assertTrue(ForegroundTypes.needsReArm(micGranted = true, gotMicType = false, wakeWanted = true))
    @Test fun noReArmWhenTheTypeWasGrantedOrListeningIsNotWantedOrThePermissionIsMissing() {
        assertFalse(ForegroundTypes.needsReArm(true, true, true)); assertFalse(ForegroundTypes.needsReArm(true, false, false)); assertFalse(ForegroundTypes.needsReArm(false, false, true))
    }
}
