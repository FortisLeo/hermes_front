package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiNode
import com.rishitgoklani.hermes_front_mobile.domain.ui.UiTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Who holds the virtual screen. */
enum class VPhase { Closed, Agent, User }

/** Everything the app shows about the virtual screen. */
data class VScreenState(
    val phase: VPhase = VPhase.Closed,
    val display: VDisplay? = null,
    /** Label of the app that was opened there. */
    val app: String = "",
    val goal: String = "",
    val progress: TaskProgress = TaskProgress(),
)

/** One reason the agent may not touch the virtual screen right now, as a speakable sentence, or null. */
fun interface AgentGate { suspend fun refusal(): String? }

/** What the agent saw: actions must name the latest [id], so nothing is done on a screen that is no longer there. */
data class Observation(val id: String, val tree: UiNode?) {
    val packageName: String get() = tree?.pkg.orEmpty()
}

/** Held during one agent operation. [check] must be called right before anything is changed. */
fun interface Fence { suspend fun check() }

/** A refusal that ends an agent operation. */
class VScreenRefused(val result: ActionResult) : Exception(result.message)

/**
 * The one virtual screen: its state, the latest observation and the rules every agent operation passes through.
 * Agent operations run one at a time. Anything that changes who holds the screen moves the epoch, which cancels the operation in flight
 * at its next [Fence.check] and makes earlier observations useless.
 */
class VirtualScreenSession(
    val screen: VirtualDisplayPort,
    val input: VirtualInputPort,
    private val trees: VirtualTreeSource,
    private val gates: List<AgentGate> = emptyList(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** How long after the user pressed Stop the agent may not start again. */
    private val stopQuietMs: Long = 30_000,
    /** Runs whenever the screen changes hands, so nothing agreed before it carries over. */
    private val onHandover: () -> Unit = {},
) {
    @Volatile private var stoppedAt: Long? = null
    @Volatile private var usedAt = 0L
    private val mutex = Mutex()
    private val _state = MutableStateFlow(VScreenState())
    val state: StateFlow<VScreenState> = _state
    @Volatile private var epoch = 0
    @Volatile private var latest: Observation? = null
    private var observations = 0

    fun observation(): Observation? = latest

    /** The state, after noticing a host that died on its own. */
    fun current(): VScreenState {
        if (_state.value.phase != VPhase.Closed && screen.display() == null) reset()
        return _state.value
    }

    /**
     * Runs one agent operation: refused while the user holds the screen, just after they pressed Stop, or by any gate; one at a time;
     * failures turned into speakable results. [closing] operations only give the screen back, so the gates do not apply to them.
     */
    suspend fun agent(closing: Boolean = false, block: suspend (Fence) -> ActionResult): ActionResult = mutex.withLock {
        val started = epoch
        used()
        val fence = Fence {
            refusal(closing)?.let { throw VScreenRefused(it) }
            if (epoch != started) throw VScreenRefused(denied(INTERRUPTED))
        }
        try {
            fence.check()
            block(fence)
        } catch (e: VScreenRefused) {
            e.result
        } catch (e: VScreenException) {
            current()
            ActionResult.failed(e.message ?: "That did not work on the virtual screen.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            current()
            ActionResult.failed("That did not work on the virtual screen.")
        }
    }

    private suspend fun refusal(closing: Boolean): ActionResult? {
        if (current().phase == VPhase.User) return denied(USER_HOLDS)
        if (closing) return null
        stoppedAt?.let { if (clock() - it < stopQuietMs) return denied(USER_STOPPED) }
        for (g in gates) g.refusal()?.let { return denied(it) }
        return null
    }

    /** The user takes the screen. The agent's operation in flight stops at its next check and its observations are void. */
    fun takeOver(): Boolean = handover(VPhase.Agent, VPhase.User)

    /** The user gives the screen back. The agent has to look again before doing anything. */
    fun handBack(): Boolean = handover(VPhase.User, VPhase.Agent)

    private fun handover(from: VPhase, to: VPhase): Boolean {
        if (current().phase != from) return false
        epoch++
        latest = null
        used()
        onHandover()
        _state.update { it.copy(phase = to) }
        return true
    }

    /** The user pressed Stop: the screen goes, and the agent stays away for a moment. */
    suspend fun stopByUser() {
        stoppedAt = clock()
        shutdown()
    }

    /** Somebody (agent or user) did something with the screen just now. */
    fun used() { usedAt = clock() }

    /** Closes a screen nobody has used for [limitMs]; a forgotten screen must not stay alive. Looking at the preview is not use. */
    suspend fun closeIfIdle(limitMs: Long = IDLE_LIMIT_MS): Boolean {
        if (current().phase == VPhase.Closed || clock() - usedAt < limitMs) return false
        shutdown()
        return true
    }

    /** The open display, or a refusal saying how to get one. */
    fun requireDisplay(): VDisplay = current().display ?: throw VScreenException(NOT_OPEN)

    /**
     * Throws unless [display] is still there. An operation checks this before it reports success: an unreadable screen and a screen whose
     * host died look the same from the tree alone. When somebody closed it on purpose, [Fence.check] gives the better reason.
     */
    suspend fun requireStillOpen(display: VDisplay, fence: Fence) {
        if (_state.value.phase != VPhase.Closed) {
            if (screen.display() != display) { current(); throw VScreenException(RemoteVirtualScreen.STOPPED) }
            try { screen.verify() } catch (e: VScreenException) { current(); throw VScreenException(RemoteVirtualScreen.STOPPED) }
        }
        fence.check()
        if (_state.value.display != display) throw VScreenException(RemoteVirtualScreen.STOPPED)
    }

    /** The element tree of the virtual display, or null when it cannot be read. */
    suspend fun readTree(display: VDisplay): UiNode? = trees.tree(display)

    /**
     * Reads the screen once it holds still (a sliding page gives coordinates that are wrong a moment later) and makes that the observation
     * later actions must name. A screen that never stops moving is taken as it is after [STILL_CHECKS] reads.
     */
    suspend fun look(display: VDisplay): Observation {
        var tree = readTree(display)
        for (i in 1..STILL_CHECKS) {
            delay(STILL_EVERY_MS)
            val next = readTree(display)
            val still = next == tree
            tree = next
            if (still) break
        }
        return remember(tree)
    }

    private fun remember(tree: UiNode?) = Observation("obs-${epoch}-${++observations}", tree).also { latest = it }

    fun opened(display: VDisplay, app: String, goal: String) {
        latest = null
        _state.update { it.copy(phase = VPhase.Agent, display = display, app = app, goal = goal.ifBlank { it.goal }) }
    }

    fun update(change: (VScreenState) -> VScreenState) = _state.update(change)

    /** Destroys the display and forgets everything about it. Never waits for an operation in flight: that one is fenced out instead. */
    suspend fun shutdown() = withContext(NonCancellable) {
        // Not cancellable: whoever asked may be cancelled by the very change this makes to the state, and the display must still go.
        reset()
        screen.destroy()
    }

    private fun reset() {
        epoch++
        latest = null
        onHandover()
        _state.value = VScreenState()
    }

    companion object {
        const val IDLE_LIMIT_MS = 10 * 60_000L
        const val NOT_OPEN = "No virtual screen is open. Open an app on it first with vscreen_open."
        const val INTERRUPTED = "That was interrupted: the virtual screen changed hands. Observe it again before doing anything else."
        private const val STILL_CHECKS = 6
        private const val STILL_EVERY_MS = 300L
        const val USER_HOLDS = "You have taken over my virtual screen, so I am leaving it alone. Press Hand back when you want me to carry on."
        const val USER_STOPPED = "You pressed Stop on my virtual screen, so I have stopped. Ask me again in a moment if you want me to start over."
        const val STALE = "That look at the virtual screen is out of date. Observe it again and use the new observation id."

        fun denied(message: String) = ActionResult(ActionResult.DENIED, message)

        /** The observation as the model reads it: the id first, so it survives a cut-off result. */
        fun describe(o: Observation, display: VDisplay, maxNodes: Int = 80): Pair<String, kotlinx.serialization.json.JsonObject> {
            val tree = o.tree
            val body = if (tree == null) "The screen could not be read. Use vscreen_observe with screenshot=true to look at it."
            else UiTree.compact(tree, maxNodes).ifBlank { "Nothing readable is on it." }
            return "observation_id ${o.id}\n$body" to buildJsonObject {
                put("observation_id", o.id); put("package", o.packageName); put("width", display.width); put("height", display.height)
            }
        }
    }
}
