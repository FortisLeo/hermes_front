package com.rishitgoklani.hermes_front_mobile.data.vscreen

import androidx.test.core.app.ApplicationProvider
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidScreenViewerTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun viewer(draw: Boolean = true, awake: Boolean = true, locked: Boolean = false) = AndroidScreenViewer(context, { draw }, { awake }, { locked })

    @Test fun saysWhatKeepsTheUserFromWatching() {
        assertNull(viewer().blocker())
        assertTrue(viewer(draw = false).blocker()!!.contains("display over other apps"))
        assertTrue(viewer(awake = false).blocker()!!.contains("locked"))
        assertTrue(viewer(locked = true).blocker()!!.contains("locked"))
    }

    @Test fun withoutTheAccessibilityServiceTheTreeLadderMovesOn() = runBlocking { assertNull(AccessibilityVirtualTree().tree(VDisplay(3, 10, 10))) }
}
