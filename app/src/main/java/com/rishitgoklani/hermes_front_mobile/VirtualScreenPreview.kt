package com.rishitgoklani.hermes_front_mobile

import android.app.Application
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HandBackVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.MoveVirtualScreenToPhone
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewButton
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewUi
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.StopVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.TakeOverVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.TouchVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualScreenSession
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualTaskPort
import com.rishitgoklani.hermes_front_mobile.ui.vscreen.PreviewCallbacks
import com.rishitgoklani.hermes_front_mobile.ui.vscreen.VScreenPreviewWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Shows the preview window while a virtual screen exists, feeds it pictures and turns its buttons into use cases. */
class VirtualScreenPreview(app: Application, private val scope: CoroutineScope, private val session: VirtualScreenSession, tasks: VirtualTaskPort) {
    private val takeOver = TakeOverVirtualScreen(session)
    private val handBack = HandBackVirtualScreen(session)
    private val stop = StopVirtualScreen(session)
    private val touch = TouchVirtualScreen(session)
    private val toPhone = MoveVirtualScreenToPhone(session, tasks)
    private val window = VScreenPreviewWindow(app, PreviewCallbacks(
        onButton = { button -> act { press(button) } },
        onTap = { x, y, long -> act { touch.tap(x, y, long) } },
        onSwipe = { x1, y1, x2, y2, ms -> act { touch.swipe(x1, y1, x2, y2, ms) } },
    ))
    @Volatile private var area: IntArray? = null

    /** Where the window is, for the guard on main-screen taps. */
    fun bounds(): IntArray? = area

    fun start() {
        scope.launch(Dispatchers.Main.immediate) {
            session.state.collectLatest { state ->
                val ui = PreviewUi.of(state)
                val display = state.display
                if (ui == null || display == null) { window.hide(); area = null; return@collectLatest }
                try { window.show(ui, display) } catch (e: Exception) { stop(); return@collectLatest }   // a screen nobody can see is closed
                while (isActive) {
                    try { session.screen.screenshot(PICTURE_WIDTH)?.let(window::frame) } catch (e: CancellationException) { throw e } catch (e: Exception) { session.current() }
                    area = window.bounds()
                    session.closeIfIdle()
                    delay(FRAME_MS)
                }
            }
        }
    }

    private suspend fun press(button: PreviewButton) {
        when (button) {
            PreviewButton.TakeOver -> takeOver()
            PreviewButton.HandBack -> handBack()
            PreviewButton.Back -> touch.back()
            PreviewButton.ToPhone -> toPhone()
            PreviewButton.Stop -> stop()
        }
    }

    private fun act(block: suspend () -> Unit) { scope.launch { block() } }

    private companion object { const val FRAME_MS = 700L; const val PICTURE_WIDTH = 360 }
}
