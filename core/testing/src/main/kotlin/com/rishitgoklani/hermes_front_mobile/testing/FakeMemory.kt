package com.rishitgoklani.hermes_front_mobile.testing

import com.rishitgoklani.hermes_front_mobile.domain.memory.MemoryPressure
import com.rishitgoklani.hermes_front_mobile.domain.memory.Trimmable

/** A native helper stand-in: counts how often it was opened and closed. */
class FakeCloseable(val id: Int) : AutoCloseable {
    var closed = false
    override fun close() { closed = true }
}

/** Records every trim request it receives. */
class RecordingTrimmable : Trimmable {
    val seen = mutableListOf<MemoryPressure>()
    override fun trim(pressure: MemoryPressure) { seen += pressure }
}
