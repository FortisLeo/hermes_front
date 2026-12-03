package com.rishitgoklani.hermes_front_mobile.ui.vscreen

import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewButton
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewUi
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VPhase
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VScreenPreviewWindowTest {
    private val display = VDisplay(5, 720, 1280)
    private val pressed = mutableListOf<PreviewButton>()
    private val touches = mutableListOf<String>()
    private var touchscreen = true
    private val window = VScreenPreviewWindow(
        ApplicationProvider.getApplicationContext(),
        PreviewCallbacks({ pressed += it }, { x, y, _ -> touches += "tap $x,$y" }, { a, b, c, d, _ -> touches += "swipe $a,$b $c,$d" }),
        fromTouchscreen = { touchscreen },
    )
    private fun ui(phase: VPhase) = PreviewUi.of(VScreenState(phase, display, "Settings"))!!
    private fun buttons(): List<Button> = (0 until window.buttons.childCount).flatMap { r -> (window.buttons.getChildAt(r) as LinearLayout).let { row -> (0 until row.childCount).map { row.getChildAt(it) as Button } } }
    private fun press(label: String) {
        val b = buttons().single { it.text == label }
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1f, 1f, 0)
        b.dispatchTouchEvent(down); down.recycle(); b.performClick()
    }
    private fun finger(action: Int, x: Float, y: Float) { val e = MotionEvent.obtain(0, 10, action, x, y, 0); window.picture.dispatchTouchEvent(e); e.recycle() }

    @Test fun offersTakeOverAndStopWhileTheAgentWorks() {
        window.show(ui(VPhase.Agent), display)
        assertTrue(window.isShowing)
        assertEquals(listOf("Take over", "Stop"), buttons().map { it.text.toString() })
        press("Take over"); press("Stop")
        assertEquals(listOf(PreviewButton.TakeOver, PreviewButton.Stop), pressed)
        window.hide(); assertFalse(window.isShowing); assertNull(window.bounds())
    }

    @Test fun handBackOnlyListensToARealFinger() {
        window.show(ui(VPhase.User), display)
        touchscreen = false; press("Hand back")
        buttons().single { it.text == "Hand back" }.performClick()
        assertTrue(pressed.isEmpty())
        press("Stop")   // stopping is allowed however it is pressed
        touchscreen = true; press("Hand back")
        assertEquals(listOf(PreviewButton.Stop, PreviewButton.HandBack), pressed)
    }

    @Test fun thePictureTakesTheFingerOnlyWhileTheUserHoldsTheScreen() {
        window.show(ui(VPhase.Agent), display)
        window.picture.layout(0, 0, 180, 320)
        finger(MotionEvent.ACTION_DOWN, 90f, 160f); finger(MotionEvent.ACTION_UP, 90f, 160f)
        assertTrue(touches.isEmpty())
        window.show(ui(VPhase.User), display)
        window.picture.layout(0, 0, 180, 320)
        finger(MotionEvent.ACTION_DOWN, 90f, 160f); finger(MotionEvent.ACTION_UP, 90f, 160f)
        finger(MotionEvent.ACTION_DOWN, 90f, 300f); finger(MotionEvent.ACTION_UP, 90f, 100f)
        touchscreen = false
        finger(MotionEvent.ACTION_DOWN, 90f, 160f); finger(MotionEvent.ACTION_UP, 90f, 160f)
        assertEquals(listOf("tap 360,640", "swipe 360,1200 360,400"), touches)
    }
}
