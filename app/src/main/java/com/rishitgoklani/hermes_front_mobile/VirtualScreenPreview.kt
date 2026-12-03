package com.rishitgoklani.hermes_front_mobile

import android.app.Application
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HandBackVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.MoveVirtualScreenToPhone
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewButton
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewFeed
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewSink
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewUi
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.StopVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.TakeOverVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.TouchVirtualScreen
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualScreenSession
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VirtualTaskPort
import com.rishitgoklani.hermes_front_mobile.ui.vscreen.PreviewCallbacks
import com.rishitgoklani.hermes_front_mobile.ui.vscreen.VScreenPreviewWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
    private val sink = object : PreviewSink {
        override fun show(ui: PreviewUi, display: VDisplay) = window.show(ui, display)
        override fun frame(jpeg: ByteArray) = window.frame(jpeg)
        override fun hide() { window.hide(); area = null }
        override fun tick() { area = window.bounds() }
    }

    /** Where the window is, for the guard on main-screen taps. */
    fun bounds(): IntArray? = area

    fun start() {
        scope.launch(Dispatchers.Main.immediate) { PreviewFeed(session, sink).run() }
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
}
