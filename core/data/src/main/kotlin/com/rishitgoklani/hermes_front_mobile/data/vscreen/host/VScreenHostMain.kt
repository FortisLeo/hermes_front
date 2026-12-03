package com.rishitgoklani.hermes_front_mobile.data.vscreen.host

import android.os.Looper
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostDispatcher
import com.rishitgoklani.hermes_front_mobile.domain.vscreen.HostProtocol
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Entry point of the screen host, a separate process started with root:
 * `CLASSPATH=<apk> app_process /system/bin com.rishitgoklani.hermes_front_mobile.data.vscreen.host.VScreenHostMain`.
 * It serves [HostProtocol] on stdin and stdout. When stdin closes (the app stopped, died or closed the screen) or nobody has asked for
 * anything for [IDLE_MS], it destroys the display, with everything on it, and exits.
 * Kept by name in proguard-rules.pro.
 */
object VScreenHostMain {
    private const val IDLE_MS = 15 * 60_000L

    @JvmStatic
    fun main(args: Array<String>) {
        @Suppress("DEPRECATION") Looper.prepareMainLooper()
        val actions = FrameworkHostActions.create()
        val dispatcher = HostDispatcher(actions)
        val lastRequest = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
        fun quit(code: Int): Nothing {
            runCatching { runBlocking { actions.destroy() } }
            exitProcess(code)
        }
        thread(isDaemon = true, name = "vscreen-idle") {
            while (true) {
                Thread.sleep(30_000)
                if ((System.nanoTime() - lastRequest.get()) / 1_000_000 > IDLE_MS) quit(2)
            }
        }
        thread(name = "vscreen-requests") {
            try {
                println(HostProtocol.READY); System.out.flush()
                System.`in`.bufferedReader().forEachLine { line ->
                    lastRequest.set(System.nanoTime())
                    if (line.isNotBlank()) { println(runBlocking { dispatcher.handle(line) }); System.out.flush() }
                    lastRequest.set(System.nanoTime())
                }
            } finally {
                quit(0)
            }
        }
        Looper.loop()
    }
}
