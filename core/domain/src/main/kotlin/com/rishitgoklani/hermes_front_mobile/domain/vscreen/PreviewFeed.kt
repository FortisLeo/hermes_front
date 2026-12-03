package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Port: the preview window as the feed drives it. */
interface PreviewSink {
    fun show(ui: PreviewUi, display: VDisplay)
    fun frame(jpeg: ByteArray)
    fun hide()
    /** After every picture, for bookkeeping that follows the window around. */
    fun tick() {}
}

/**
 * Keeps the preview window in step with the session: every state change redraws it, while pictures are fetched on their own loop that
 * only restarts when the display itself changes (a progress update must not interrupt a request to the host).
 */
class PreviewFeed(private val session: VirtualScreenSession, private val sink: PreviewSink, private val frameEveryMs: Long = 700, private val pictureWidth: Int = 360) {
    suspend fun run(): Unit = coroutineScope {
        launch {
            session.state.collect { state ->
                val ui = PreviewUi.of(state)
                val display = state.display
                if (ui == null || display == null) sink.hide()
                else try {
                    sink.show(ui, display)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.stopByUser()   // a screen nobody can see is closed
                }
            }
        }
        session.state.map { it.display }.distinctUntilChanged().collectLatest { display ->
            while (display != null && isActive) {
                try {
                    session.screen.screenshot(pictureWidth)?.let(sink::frame)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    session.current()   // notices a host that died
                }
                sink.tick()
                session.closeIfIdle()
                delay(frameEveryMs)
            }
        }
    }
}
