package com.rishitgoklani.hermes_front_mobile.ui.avatar

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import com.rishitgoklani.hermes_front_mobile.domain.avatar.AvatarState
import com.rishitgoklani.hermes_front_mobile.domain.sense.Sway
import com.rishitgoklani.hermes_front_mobile.domain.avatar.floating.BubbleGeometry
import com.rishitgoklani.hermes_front_mobile.domain.avatar.floating.BubblePos
import com.rishitgoklani.hermes_front_mobile.engine.vrmgl.ModelSpec
import com.rishitgoklani.hermes_front_mobile.engine.vrmgl.QualityLevel
import com.rishitgoklani.hermes_front_mobile.engine.vrmgl.VrmGlView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.io.File

/** Lets the floating window ask the main screen's GL view to give its GPU memory back at once (see [VrmGlView.releaseGpuNow]). */
class AvatarSurfaces {
    @Volatile internal var releaseMain: (() -> Boolean)? = null
    /** Main thread. True when the main view had something to release. */
    fun releaseMainNow(): Boolean = releaseMain?.invoke() ?: false
}

/**
 * The avatar alone, no card and no background, in a see-through TYPE_APPLICATION_OVERLAY window at the bottom right over other apps.
 * Wrap-sized (touches elsewhere reach the app below), not focusable. Drag moves it (position remembered, clamped), a tap opens the app,
 * a long press hides it. The GL view and its EGL context exist only while shown. Everything runs on the main thread.
 */
class FloatingAvatarWindow(
    private val context: Context, private val startup: AvatarStartup, private val libraryDir: File, private val clipsDir: File,
    private val surfaces: AvatarSurfaces, private val state: Flow<AvatarState>, private val sway: Flow<Sway>,
    private val loadPos: () -> BubblePos?, private val savePos: (BubblePos) -> Unit,
    private val onOpenApp: () -> Unit, private val onDismiss: () -> Unit,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var view: VrmGlView? = null; private var params: WindowManager.LayoutParams? = null; private var feed: Job? = null; private var motionFeed: Job? = null
    private var callbacks: ComponentCallbacks2? = null
    private val density get() = context.resources.displayMetrics.density
    private val w get() = (WIDTH_DP * density).toInt(); private val h get() = (HEIGHT_DP * density).toInt()
    private val screenW get() = context.resources.displayMetrics.widthPixels; private val screenH get() = context.resources.displayMetrics.heightPixels
    private val margin get() = (MARGIN_DP * density).toInt()

    val isShowing: Boolean get() = view != null

    @SuppressLint("ClickableViewAccessibility")
    fun show(model: ModelRequest) {
        if (view != null) { view?.want(spec(model), null); return }
        surfaces.releaseMainNow()   // never two copies of the model on the GPU
        val config = com.rishitgoklani.hermes_front_mobile.engine.vrmgl.QualityPresets.resolve(QualityLevel.Low, true, 0L).copy(transparent = true)
        val v = VrmGlView(context, config, deviceTextureBudget(context) / 2).also {
            it.clipsDir = File(clipsDir, "clips"); it.cache = startup.cache; it.setBackgroundColor(0)
            it.want(spec(model), null); it.onResume()
        }
        val start = BubbleGeometry.clamp(loadPos() ?: BubbleGeometry.defaultPos(screenW, screenH, w, h, margin), screenW, screenH, w, h)
        val lp = WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = start.x; y = start.y }
        v.setOnTouchListener(dragListener(lp))
        wm.addView(v, lp); view = v; params = lp
        feed = scope.launch { state.collect { s -> view?.setInput(EngineInputMapper.input(s, activity = "idle")) } }
        motionFeed = scope.launch { sway.collect { view?.setMotion(it) } }
        callbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) { view?.onTrimMemory(level) }
            override fun onConfigurationChanged(newConfig: Configuration) {}
            @Deprecated("Replaced by onTrimMemory") override fun onLowMemory() { view?.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) }
        }.also { context.applicationContext.registerComponentCallbacks(it) }
    }

    /** Removes the window and gives the GL view and its EGL context back completely. */
    fun hide() {
        feed?.cancel(); feed = null; motionFeed?.cancel(); motionFeed = null
        callbacks?.let { context.applicationContext.unregisterComponentCallbacks(it) }; callbacks = null
        val v = view ?: return; view = null; params = null
        runCatching { wm.removeView(v) }; v.onPause(); v.release()
    }

    private fun spec(m: ModelRequest) = ModelSpec(m.key, File(libraryDir, "${m.key}.vrm"), minOf(m.cap, 512))

    @SuppressLint("ClickableViewAccessibility")
    private fun dragListener(lp: WindowManager.LayoutParams): android.view.View.OnTouchListener {
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat(); val longPress = ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false; var downAt = 0L
        return android.view.View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false; downAt = e.eventTime; true }
                MotionEvent.ACTION_MOVE -> {
                    if (!BubbleGeometry.isTap(downX, downY, e.rawX, e.rawY, slop)) moved = true
                    if (moved) { val p = BubbleGeometry.clamp(BubblePos(startX + (e.rawX - downX).toInt(), startY + (e.rawY - downY).toInt()), screenW, screenH, w, h); lp.x = p.x; lp.y = p.y; view?.let { runCatching { wm.updateViewLayout(it, lp) } } }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    when {
                        moved -> { val p = BubbleGeometry.snap(BubblePos(lp.x, lp.y), screenW, screenH, w, h, margin); lp.x = p.x; lp.y = p.y; view?.let { runCatching { wm.updateViewLayout(it, lp) } }; savePos(p) }
                        e.eventTime - downAt >= longPress -> onDismiss()
                        else -> onOpenApp()
                    }
                    true
                }
                else -> true
            }
        }
    }

    private companion object { const val WIDTH_DP = 150f; const val HEIGHT_DP = 220f; const val MARGIN_DP = 12f }
}
