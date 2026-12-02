package com.rishitgoklani.hermes_front_mobile.ui.avatar

import org.junit.Assert.assertEquals
import org.junit.Test

class AvatarSurfacesTest {
    @Test fun releasingWithoutAMainViewDoesNothing() { assertEquals(false, AvatarSurfaces().releaseMainNow()) }

    @Test fun releaseIsForwardedToTheMainViewAndReportsItsAnswer() {
        val s = AvatarSurfaces(); var calls = 0
        s.releaseMain = { calls++; true }
        assertEquals(true, s.releaseMainNow()); assertEquals(1, calls)
    }
}
