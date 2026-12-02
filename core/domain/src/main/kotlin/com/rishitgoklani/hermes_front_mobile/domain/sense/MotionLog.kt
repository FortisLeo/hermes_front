package com.rishitgoklani.hermes_front_mobile.domain.sense

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class MotionSensors(val accelerometer: Boolean = false, val gyroscope: Boolean = false)

data class MotionEntry(val kind: MotionKind, val atMs: Long)

/** The last few movements and which sensors this phone has. */
class MotionLog(private val keep: Int = 20) {
    @Volatile var sensors = MotionSensors()
    private val entries = ArrayDeque<MotionEntry>()
    private val _latest = MutableStateFlow<MotionEntry?>(null)
    val latest: StateFlow<MotionEntry?> = _latest

    fun add(kind: MotionKind, atMs: Long) {
        val e = MotionEntry(kind, atMs)
        synchronized(entries) { entries.addFirst(e); while (entries.size > keep) entries.removeLast() }
        _latest.value = e
    }

    /** Newest first. */
    fun recent(): List<MotionEntry> = synchronized(entries) { entries.toList() }
}
