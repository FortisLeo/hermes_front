package com.rishitgoklani.hermes_front_mobile.domain.avatar.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingAvatarTest {
    private val ok = FloatingInputs(enabled = true, overlayAllowed = true, appVisible = false, inPip = false, killActive = false, safeMode = false, hasAvatar = true, dismissedUntilOpen = false)

    @Test fun showsWhenMinimisedAndAllowed() { assertTrue(FloatingAvatarPolicy.shouldShow(ok)); assertNull(FloatingAvatarPolicy.reason(ok)) }
    @Test fun hiddenWhenAppIsOpen() { assertFalse(FloatingAvatarPolicy.shouldShow(ok.copy(appVisible = true))); assertEquals("the app is open", FloatingAvatarPolicy.reason(ok.copy(appVisible = true))) }
    @Test fun hiddenInPipKillSafeEyesOrDismissed() {
        listOf(ok.copy(inPip = true), ok.copy(killActive = true), ok.copy(safeMode = true), ok.copy(hasAvatar = false), ok.copy(dismissedUntilOpen = true), ok.copy(enabled = false), ok.copy(overlayAllowed = false))
            .forEach { assertFalse(it.toString(), FloatingAvatarPolicy.shouldShow(it)); assertTrue(FloatingAvatarPolicy.reason(it) != null) }
    }
    @Test fun noteOnlyWhileShowing() { assertTrue(FloatingAvatarPolicy.note(ok)!!.contains("bottom right")); assertNull(FloatingAvatarPolicy.note(ok.copy(appVisible = true))) }

    @Test fun defaultIsBottomRightWithMargin() { assertEquals(BubblePos(1080 - 300 - 16, 2400 - 400 - 16), BubbleGeometry.defaultPos(1080, 2400, 300, 400, 16)) }
    @Test fun clampKeepsItOnScreen() {
        assertEquals(BubblePos(0, 0), BubbleGeometry.clamp(BubblePos(-50, -9), 1080, 2400, 300, 400))
        assertEquals(BubblePos(780, 2000), BubbleGeometry.clamp(BubblePos(5000, 5000), 1080, 2400, 300, 400))
        assertEquals(BubblePos(0, 0), BubbleGeometry.clamp(BubblePos(10, 10), 100, 100, 300, 400))
    }
    @Test fun snapGoesToTheNearerSide() {
        assertEquals(16, BubbleGeometry.snap(BubblePos(100, 500), 1080, 2400, 300, 400, 16).x)
        assertEquals(1080 - 300 - 16, BubbleGeometry.snap(BubblePos(600, 500), 1080, 2400, 300, 400, 16).x)
        assertEquals(500, BubbleGeometry.snap(BubblePos(600, 500), 1080, 2400, 300, 400, 16).y)
    }
    @Test fun dismissZoneIsAtTheBottomCentre() {
        assertTrue(BubbleGeometry.inDismissZone(BubblePos(390, 2200), 300, 400, 1080, 2400, 200))
        assertFalse(BubbleGeometry.inDismissZone(BubblePos(0, 100), 300, 400, 1080, 2400, 200))
    }
    @Test fun tapVersusDrag() { assertTrue(BubbleGeometry.isTap(10f, 10f, 14f, 12f, 24f)); assertFalse(BubbleGeometry.isTap(10f, 10f, 90f, 10f, 24f)) }
}
