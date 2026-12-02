package com.rishitgoklani.hermes_front_mobile.domain.memory

import java.util.concurrent.CopyOnWriteArrayList

/**
 * How hard the system is asking the app to give memory back, mildest first. Android's trim levels map onto it ([fromTrimLevel]).
 * Since Android 14 only UI_HIDDEN and BACKGROUND are still delivered, so everything that can shrink must act on one of those two.
 */
enum class MemoryPressure {
    /** In front, but the system is starting to run low (RUNNING_MODERATE). */
    Running,
    /** The user left the app: whatever only helps what is on screen can go (UI_HIDDEN). */
    UiHidden,
    /** The process sits in the background list (BACKGROUND), or is in front while the system is low (RUNNING_LOW). */
    Background,
    /** The process is next in line to be killed, or the system is critically low (MODERATE, COMPLETE, RUNNING_CRITICAL, onLowMemory). */
    Critical;

    companion object {
        // android.content.ComponentCallbacks2 values, repeated here so the mapping is tested without Android.
        const val TRIM_MEMORY_RUNNING_MODERATE = 5
        const val TRIM_MEMORY_RUNNING_LOW = 10
        const val TRIM_MEMORY_RUNNING_CRITICAL = 15
        const val TRIM_MEMORY_UI_HIDDEN = 20
        const val TRIM_MEMORY_BACKGROUND = 40
        const val TRIM_MEMORY_MODERATE = 60
        const val TRIM_MEMORY_COMPLETE = 80

        /** Null for levels below RUNNING_MODERATE (nothing to do). */
        fun fromTrimLevel(level: Int): MemoryPressure? = when {
            level >= TRIM_MEMORY_MODERATE -> Critical
            level >= TRIM_MEMORY_BACKGROUND -> Background
            level >= TRIM_MEMORY_UI_HIDDEN -> UiHidden
            level >= TRIM_MEMORY_RUNNING_CRITICAL -> Critical
            level >= TRIM_MEMORY_RUNNING_LOW -> Background
            level >= TRIM_MEMORY_RUNNING_MODERATE -> Running
            else -> null
        }
    }
}

/** Something holding memory it can rebuild later. Called on the main thread: must return quickly (hand slow work to a background thread). */
fun interface Trimmable { fun trim(pressure: MemoryPressure) }

/**
 * When each kind of memory goes, in one table so the trade-offs are reviewed together: what is cheap to rebuild goes early,
 * what costs the user a delay (the wake-word model takes seconds to load) only when the app is really in the background.
 */
object TrimPolicy {
    /** Decoded posters and a preloaded model only speed up the next frame on screen. */
    fun dropScreenCaches(p: MemoryPressure): Boolean = p >= MemoryPressure.UiHidden
    /** Idle native clients (text recognition, object detection) reload in well under a second. */
    fun closeIdleClients(p: MemoryPressure): Boolean = p >= MemoryPressure.UiHidden
    /** The wake-word model (tens of MB of native memory, seconds to reload): only in the background and only while nothing listens. */
    fun releaseWakeModel(p: MemoryPressure, wakeListening: Boolean): Boolean = !wakeListening && p >= MemoryPressure.Background
    /** How many diagnostic API log entries survive (null: keep them all). */
    fun apiLogKeep(p: MemoryPressure): Int? = when (p) { MemoryPressure.Critical -> 20; MemoryPressure.Background -> 100; else -> null }
}

/**
 * Registry of everything that can give memory back (a new cache registers itself; nothing else changes). One system request fans
 * out to every target; a target that throws is reported through [onError] and never stops the others.
 */
class MemoryTrimmer(private val onError: (String, Throwable) -> Unit = { _, _ -> }) {
    private val targets = CopyOnWriteArrayList<Pair<String, Trimmable>>()

    fun register(name: String, target: Trimmable) { targets += name to target }

    /** Entry point for ComponentCallbacks2.onTrimMemory. */
    fun onTrimLevel(level: Int) { MemoryPressure.fromTrimLevel(level)?.let(::trim) }

    fun trim(pressure: MemoryPressure) {
        for ((name, target) in targets) {
            try { target.trim(pressure) } catch (e: Exception) { onError(name, e) }
        }
    }

    val names: List<String> get() = targets.map { it.first }
}
