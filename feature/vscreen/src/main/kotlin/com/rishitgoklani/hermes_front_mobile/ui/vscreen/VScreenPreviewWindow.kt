package com.rishitgoklani.hermes_front_mobile.ui.vscreen

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewButton
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewGeometry
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.PreviewUi
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay

/** What the window reports back. Touches are in virtual screen coordinates. */
class PreviewCallbacks(
    val onButton: (PreviewButton) -> Unit,
    val onTap: (x: Int, y: Int, long: Boolean) -> Unit,
    val onSwipe: (x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) -> Unit,
)

/**
 * The live preview of the agent's screen in a TYPE_APPLICATION_OVERLAY window over whatever the user is doing: title (drag to move), the
 * picture, what the agent is doing, and Take over and Stop. While the user holds the screen the picture is larger and takes their finger.
 * Not focusable, so the app underneath keeps the keyboard. Everything runs on the main thread.
 */
class VScreenPreviewWindow(
    private val context: Context,
    private val callbacks: PreviewCallbacks,
    /** Hand back is only honoured for a finger on the real touchscreen, never for an injected tap. */
    private val fromTouchscreen: (MotionEvent) -> Boolean = ::isRealTouch,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density get() = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    internal var root: LinearLayout? = null; private set
    private lateinit var title: TextView
    private lateinit var status: TextView
    internal lateinit var picture: ImageView; private set
    internal lateinit var buttons: LinearLayout; private set
    private var params: WindowManager.LayoutParams? = null
    private var shown: PreviewUi? = null
    private var display: VDisplay? = null

    val isShowing: Boolean get() = root != null

    fun show(ui: PreviewUi, screen: VDisplay) {
        display = screen
        if (root == null) add()
        if (ui == shown) return
        shown = ui
        title.text = ui.title
        status.text = ui.status
        val width = dp(if (ui.touchable) LARGE_DP else SMALL_DP)
        picture.layoutParams = LinearLayout.LayoutParams(width, width * screen.height / screen.width)
        buttons.removeAllViews()
        ui.buttons.chunked(2).forEach { pair ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { row.addView(button(it), LinearLayout.LayoutParams(width / 2, LinearLayout.LayoutParams.WRAP_CONTENT)) }
            buttons.addView(row)
        }
        relayout()
    }

    fun frame(jpeg: ByteArray) {
        if (root == null) return
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.let(picture::setImageBitmap)
    }

    fun hide() {
        val view = root ?: return
        root = null; shown = null; params = null
        runCatching { wm.removeView(view) }
    }

    /** Left, top, right, bottom on the user's screen, or null when hidden. */
    fun bounds(): IntArray? {
        val view = root ?: return null
        if (view.width == 0) return null
        val at = IntArray(2).also(view::getLocationOnScreen)
        return intArrayOf(at[0], at[1], at[0] + view.width, at[1] + view.height)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun add() {
        title = TextView(context).apply { setTextColor(Color.WHITE); textSize = 12f; maxLines = 1; setPadding(0, 0, 0, dp(4)) }
        picture = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(Color.BLACK); contentDescription = "Preview of Deskbot's screen" }
        status = TextView(context).apply { setTextColor(Color.LTGRAY); textSize = 11f; maxLines = 3; setPadding(0, dp(4), 0, dp(4)) }
        buttons = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply { setColor(Color.argb(235, 18, 20, 28)); cornerRadius = dp(14).toFloat() }
        }
        view.addView(title, LinearLayout.LayoutParams(dp(SMALL_DP), LinearLayout.LayoutParams.WRAP_CONTENT))
        view.addView(picture)
        view.addView(status, LinearLayout.LayoutParams(dp(SMALL_DP), LinearLayout.LayoutParams.WRAP_CONTENT))
        view.addView(buttons)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(8); y = dp(72) }
        title.setOnTouchListener(drag(lp))
        picture.setOnTouchListener(touch())
        wm.addView(view, lp); root = view; params = lp
    }

    private fun relayout() {
        val view = root ?: return
        params?.let { runCatching { wm.updateViewLayout(view, it) } }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun button(which: PreviewButton) = Button(context).apply {
        text = which.label; textSize = 11f; isAllCaps = false; minWidth = 0; minimumWidth = 0; maxLines = 2; setPadding(dp(4), dp(4), dp(4), dp(4))
        var real = false
        setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) real = fromTouchscreen(e); false }
        // Giving the screen to the agent is the one thing an agent must not do for the user. Everything else only takes power away from it.
        setOnClickListener { if (which != PreviewButton.HandBack || real) callbacks.onButton(which); real = false }
    }

    private fun drag(lp: WindowManager.LayoutParams): View.OnTouchListener {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        return View.OnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y }
                MotionEvent.ACTION_MOVE -> { lp.x = (startX + e.rawX - downX).toInt().coerceAtLeast(0); lp.y = (startY + e.rawY - downY).toInt().coerceAtLeast(0); relayout() }
            }
            true
        }
    }

    private fun touch(): View.OnTouchListener {
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        var downX = 0f; var downY = 0f; var downAt = 0L; var real = false
        return View.OnTouchListener { v, e ->
            val screen = display
            if (shown?.touchable != true || screen == null) return@OnTouchListener true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; downAt = e.eventTime; real = fromTouchscreen(e) }
                MotionEvent.ACTION_UP -> if (real) {
                    val from = PreviewGeometry.toDisplay(downX, downY, v.width, v.height, screen) ?: return@OnTouchListener true
                    if (PreviewGeometry.isTap(downX, downY, e.x, e.y, slop)) callbacks.onTap(from.first, from.second, e.eventTime - downAt >= ViewConfiguration.getLongPressTimeout())
                    else PreviewGeometry.toDisplay(e.x.coerceIn(0f, v.width.toFloat()), e.y.coerceIn(0f, v.height.toFloat()), v.width, v.height, screen)
                        ?.let { to -> callbacks.onSwipe(from.first, from.second, to.first, to.second, e.eventTime - downAt) }
                }
            }
            true
        }
    }

    private companion object {
        const val SMALL_DP = 164
        const val LARGE_DP = 260
        fun isRealTouch(e: MotionEvent): Boolean = InputDevice.getDevice(e.deviceId)?.let { !it.isVirtual } ?: false
    }
}
