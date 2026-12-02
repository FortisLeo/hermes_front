/*
 * Portions adapted from Agent-VScreen (https://github.com/kilolonion/agent-vscreen, commit a759e70d8dd4abe467ff262c34ae66e4f2146d86):
 * obtaining a system context in an app_process helper (RootMain), hiding the keyboard on the virtual display (VScreenShellMain)
 * and injecting input with the display id set (VScreenDisplayService).
 *
 * MIT License
 * Copyright (c) 2026 kilolonion
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files
 * (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge,
 * publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do
 * so, subject to the following conditions: the above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software. THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND.
 */
package com.rishitgoklani.hermes_front_mobile.data.vscreen.host

import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.UiAutomation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.rishitgoklani.hermes_front_mobile.data.ui.NodeMapper
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostActions
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.TaskListParser
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplay
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VDisplaySpec
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VKey
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.VTask
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * [HostActions] with framework calls, inside the privileged host process (uid shell or root). It owns at most one trusted virtual display;
 * every event it injects carries that display's id, and it injects nothing when there is none.
 */
@RequiresApi(33)
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "WrongConstant", "BlockedPrivateApi", "SoonBlockedPrivateApi")
class FrameworkHostActions private constructor(private val context: Context) : HostActions {
    private var virtual: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var current: VDisplay? = null
    private val frameLock = Any()
    private var frame: Bitmap? = null
    private val pump = HandlerThread("vscreen-frames").apply { start() }

    override fun display(): VDisplay? = current

    override suspend fun create(spec: VDisplaySpec): VDisplay {
        check(current == null) { "a display already exists" }
        val images = ImageReader.newInstance(spec.width, spec.height, PixelFormat.RGBA_8888, 3)
        // Every frame is taken off the reader whether anybody looks or not: a full queue stalls the display.
        images.setOnImageAvailableListener({ r -> runCatching { keep(r, spec.width, spec.height) } }, Handler(pump.looper))
        val manager = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)
        val made = manager.createVirtualDisplay(NAME, spec.width, spec.height, spec.dpi, images.surface, FLAGS) ?: error("the system returned no display")
        val id = made.display.displayId
        if (id <= 0) { made.release(); images.close(); error("the system returned display $id") }
        virtual = made; reader = images
        // Without this the keyboard of a field focused on the virtual display would pop up on the user's screen.
        try { hideKeyboard(id) } catch (e: Throwable) { release(); throw e }
        return VDisplay(id, spec.width, spec.height).also { current = it }
    }

    override suspend fun destroy() = release()

    private fun release() {
        current = null
        virtual?.release(); virtual = null
        reader?.close(); reader = null
        synchronized(frameLock) { frame = null }
    }

    private fun keep(r: ImageReader, width: Int, height: Int) {
        val image = r.acquireLatestImage() ?: return
        image.use {
            val plane = it.planes[0]
            val padded = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val clean = Bitmap.createBitmap(padded, 0, 0, width, height)
            synchronized(frameLock) { frame = clean }
        }
    }

    override suspend fun screenshot(maxWidth: Int): ByteArray? {
        val picture = synchronized(frameLock) { frame } ?: return null
        val scaled = if (picture.width > maxWidth) Bitmap.createScaledBitmap(picture, maxWidth, picture.height * maxWidth / picture.width, true) else picture
        return ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
    }

    override suspend fun tap(x: Int, y: Int, durationMs: Long): Boolean {
        val down = SystemClock.uptimeMillis()
        val pressed = touch(down, MotionEvent.ACTION_DOWN, x.toFloat(), y.toFloat())
        Thread.sleep(durationMs)
        return touch(down, MotionEvent.ACTION_UP, x.toFloat(), y.toFloat()) && pressed
    }

    /** One finger only: two-finger gestures are never produced (they crash the input system on some phones). */
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val down = SystemClock.uptimeMillis()
        var ok = touch(down, MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat())
        val steps = (durationMs / 12).toInt().coerceIn(4, 120)
        for (i in 1..steps) {
            Thread.sleep(durationMs / steps)
            val t = i.toFloat() / steps
            ok = touch(down, MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * t, y1 + (y2 - y1) * t) && ok
        }
        return touch(down, MotionEvent.ACTION_UP, x2.toFloat(), y2.toFloat()) && ok
    }

    private fun touch(downTime: Long, action: Int, x: Float, y: Float): Boolean {
        val finger = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val at = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, arrayOf(finger), arrayOf(at), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        return try { inject(event) } finally { event.recycle() }
    }

    override suspend fun key(key: VKey): Boolean {
        val now = SystemClock.uptimeMillis()
        fun event(action: Int) = KeyEvent(now, SystemClock.uptimeMillis(), action, key.code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
        val pressed = inject(event(KeyEvent.ACTION_DOWN))
        return inject(event(KeyEvent.ACTION_UP)) && pressed
    }

    /** Sets the focused field's text through accessibility (any language); when no field takes it, types the characters that have keys. */
    override suspend fun typeText(text: String): Boolean {
        if (setFocusedText(text)) return true
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) ?: return false
        return events.fold(true) { ok, e ->
            inject(KeyEvent(e.downTime, SystemClock.uptimeMillis(), e.action, e.keyCode, e.repeatCount, e.metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, e.scanCode, e.flags, InputDevice.SOURCE_KEYBOARD)) && ok
        }
    }

    private fun setFocusedText(text: String): Boolean = runCatching {
        withAutomation { roots ->
            val field = roots.firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { f -> f.isEditable && !f.isPassword } }
            field?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }) ?: false
        }
    }.getOrDefault(false)

    /** Second way to read the screen, for when the app's accessibility service is off. */
    override suspend fun tree(): UiNode? = withAutomation { NodeMapper.windows(it) }

    /**
     * A short-lived UiAutomation that does not suspend other accessibility services (the default one would unbind the app's), looking only
     * at the windows of our display, topmost first.
     */
    private fun <T> withAutomation(block: (List<AccessibilityNodeInfo>) -> T): T {
        val id = requireNotNull(current) { "no virtual display" }.id
        val thread = HandlerThread("vscreen-automation").apply { start() }
        val connection = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        val automation = UiAutomation::class.java.getDeclaredConstructor(Looper::class.java, Class.forName("android.app.IUiAutomationConnection"))
            .apply { isAccessible = true }.newInstance(thread.looper, connection)
        try {
            UiAutomation::class.java.getMethod("connect", Int::class.javaPrimitiveType).invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            try {
                automation.serviceInfo = automation.serviceInfo.apply {
                    flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                        AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                }
                val windows = automation.windowsOnAllDisplays.get(id).orEmpty()
                return block(windows.sortedByDescending { it.layer }.mapNotNull { it.root })
            } finally {
                UiAutomation::class.java.getMethod("disconnect").invoke(automation)
            }
        } finally {
            thread.quitSafely()
        }
    }

    override suspend fun tasks(): List<VTask> = TaskListParser.parse(run("am", "stack", "list").second)

    /** A new task on our display (NEW_TASK | MULTIPLE_TASK), so a copy the user already has stays where it is. */
    override suspend fun launch(component: String): String? {
        val id = requireNotNull(current) { "no virtual display" }.id
        val (code, out) = run("am", "start", "-W", "--display", id.toString(), "-f", "0x18000000", "-n", component)
        return if (code == 0 && !out.contains("Error", ignoreCase = false) && !out.contains("Exception")) null else out.lineSequence().firstOrNull { "Error" in it || "Exception" in it }?.trim() ?: "am start failed"
    }

    override suspend fun moveTask(taskId: Int, displayId: Int): Boolean = run("am", "display", "move-stack", taskId.toString(), displayId.toString()).first == 0

    override suspend fun removeTask(taskId: Int): Boolean = run("am", "stack", "remove", taskId.toString()).first == 0

    private fun run(vararg command: String): Pair<Int, String> {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        var out = ""
        val reader = Thread { out = runCatching { process.inputStream.bufferedReader().readText() }.getOrDefault("") }.apply { start() }
        if (!process.waitFor(20, TimeUnit.SECONDS)) { process.destroyForcibly(); return 124 to "Error: timed out" }
        reader.join(2_000)
        return process.exitValue() to out
    }

    private val inputManager: Any by lazy { Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)!! }

    private fun inject(event: InputEvent): Boolean {
        val id = current?.id ?: return false
        check(id > 0)
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, id)
        // Mode 2: wait until the event has been handled, so the next step sees its effect.
        return inputManager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType).invoke(inputManager, event, 2) as Boolean
    }

    private fun hideKeyboard(displayId: Int) {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "window") as IBinder
        val windowManager = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
        windowManager.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(windowManager, displayId, IME_HIDE)
    }

    companion object {
        private const val NAME = "deskbot-agent-screen"
        private const val IME_HIDE = 2
        // Hidden VIRTUAL_DISPLAY_FLAG_* values. TRUSTED lets other apps run there; DESTROY_CONTENT_ON_REMOVAL keeps them from jumping to the
        // user's screen when the display goes; OWN_FOCUS with STEAL_TOP_FOCUS_DISABLED leaves the user's keyboard focus alone.
        private const val PUBLIC = 1
        private const val OWN_CONTENT_ONLY = 1 shl 3
        private const val SUPPORTS_TOUCH = 1 shl 6
        private const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val TRUSTED = 1 shl 10
        private const val OWN_DISPLAY_GROUP = 1 shl 11
        private const val TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val OWN_FOCUS = 1 shl 14
        private const val STEAL_TOP_FOCUS_DISABLED = 1 shl 16
        const val FLAGS = PUBLIC or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or DESTROY_CONTENT_ON_REMOVAL or TRUSTED or OWN_DISPLAY_GROUP or
            TOUCH_FEEDBACK_DISABLED or OWN_FOCUS or STEAL_TOP_FOCUS_DISABLED

        /** Needs the main looper to be prepared. A context that names the package matching our uid, which the display service checks. */
        fun create(): FrameworkHostActions {
            val activityThread = Class.forName("android.app.ActivityThread")
            val system = activityThread.getMethod("getSystemContext").invoke(activityThread.getMethod("systemMain").invoke(null)) as Context
            val pkg = if (Process.myUid() == Process.SHELL_UID) "com.android.shell" else "android"
            return FrameworkHostActions(object : ContextWrapper(system) {
                override fun getPackageName() = pkg
                override fun getOpPackageName() = pkg
                override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(Process.myUid()).setPackageName(pkg).build()
                override fun getApplicationContext(): Context = this
            })
        }
    }
}
