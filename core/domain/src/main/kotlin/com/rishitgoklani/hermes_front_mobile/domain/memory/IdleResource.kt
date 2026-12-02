package com.rishitgoklani.hermes_front_mobile.domain.memory

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A heavy helper with native memory behind it (a text recognizer, the wake-word model): created on first [use], shared by
 * concurrent users, and closed again when nobody needs it, either [idleMs] after the last user left (null: never on its own),
 * on [release], or when [trim] reports pressure that [closeOn] accepts. It is never closed while a [use] block runs.
 */
class IdleResource<T : AutoCloseable>(
    private val scope: CoroutineScope,
    private val idleMs: Long? = null,
    private val closeOn: (MemoryPressure) -> Boolean = TrimPolicy::closeIdleClients,
    private val create: suspend () -> T,
) : Trimmable {
    private val mutex = Mutex()
    private var value: T? = null
    private var users = 0
    private var closer: Job? = null

    /** True while the resource is open (for tests and diagnostics). */
    val isOpen: Boolean get() = value != null

    suspend fun <R> use(block: suspend (T) -> R): R {
        val v = mutex.withLock {
            closer?.cancel(); closer = null
            val v = value ?: create().also { value = it }   // a failed create leaves nothing to undo
            users++
            v
        }
        try {
            return block(v)
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    users--
                    if (users == 0) idleMs?.let { ms -> closer = scope.launch { delay(ms); mutex.withLock { closer = null; if (users == 0) closeNow() } } }
                }
            }
        }
    }

    /** Closes it now unless someone is using it. True when something was closed. */
    suspend fun release(): Boolean = mutex.withLock {
        if (users > 0 || value == null) return@withLock false
        closer?.cancel(); closer = null
        closeNow(); true
    }

    override fun trim(pressure: MemoryPressure) {
        if (closeOn(pressure)) scope.launch { release() }
    }

    private fun closeNow() {
        val v = value ?: return
        value = null
        runCatching { v.close() }
    }
}
