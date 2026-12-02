package com.rishitgoklani.hermes_front_mobile.domain.root

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class RootStatus { Unknown, Rooted, NotRooted }

/** Port: one attempt to get a root shell. Must return quickly and never throw for "there is no root". */
fun interface RootProbe { suspend fun probe(): Boolean }

/** Port: whether this phone gives the app root. Probed once, cached, and re-checkable (the user may grant root later). */
interface RootAccess {
    val status: StateFlow<RootStatus>
    /** The cached answer; probes first when nothing is cached yet. */
    suspend fun isRooted(): Boolean
    /** Forgets the cached answer and probes again. */
    suspend fun recheck(): Boolean
}

class CachedRootAccess(private val probe: RootProbe) : RootAccess {
    private val mutex = Mutex()
    private val state = MutableStateFlow(RootStatus.Unknown)
    override val status: StateFlow<RootStatus> = state

    override suspend fun isRooted(): Boolean {
        val cached = state.value
        if (cached != RootStatus.Unknown) return cached == RootStatus.Rooted
        return mutex.withLock { if (state.value == RootStatus.Unknown) ask() else state.value == RootStatus.Rooted }
    }

    override suspend fun recheck(): Boolean = mutex.withLock { ask() }

    private suspend fun ask(): Boolean {
        val rooted = try { probe.probe() } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        state.value = if (rooted) RootStatus.Rooted else RootStatus.NotRooted
        return rooted
    }
}
