package com.rishitgoklani.hermes_front_mobile.domain.eval

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Replace the [nth] (1-based) call of [tool] in this eval run with [result], to check how the bot recovers from a failed step. */
data class Injection(val tool: String, val nth: Int, val result: ActionResult)

/**
 * One tool call seen while eval mode was on. [mode] says what happened: real (ran), dry (faked), denied (refused by the eval rules) or injected.
 * [message] keeps what screen-reading tools returned, so scenarios can check milestones against the screen.
 */
data class RecordedCall(
    val seq: Int, val tool: String, val args: JsonObject, val source: String, val atMs: Long,
    val mode: String, val status: String, val message: String, val data: JsonObject?,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("seq", seq); put("tool", tool); put("args", args); put("source", source); put("at_ms", atMs)
        put("mode", mode); put("status", status); put("message", message); put("data", data ?: JsonNull)
    }
}

/** Port: remembers that eval mode is on, with its profile, so a restarted app does not carry on a run with real side effects. */
interface EvalStore {
    fun save(profile: EvalProfile, atMs: Long)
    fun clear()
    /** The saved profile and when it was saved, or null. */
    fun load(): Pair<EvalProfile, Long>?
}

/**
 * Eval mode (debug builds only): while [active], every capability call goes through [EvalExecutor], which records it and fakes or refuses it
 * according to [profile]. The record is a bounded ring of the last [capacity] calls; [start] clears it.
 */
class EvalMode(private val clock: () -> Long = System::currentTimeMillis, private val capacity: Int = 400, private val store: EvalStore? = null) {
    @Volatile var active: Boolean = false; private set
    @Volatile var profile: EvalProfile = EvalProfile.Dry; private set
    private val lock = Any()
    private val calls = ArrayDeque<RecordedCall>()
    private val counts = HashMap<String, Int>()
    private var injections: List<Injection> = emptyList()
    private var seq = 0
    @Volatile var startedAtMs: Long = 0L; private set

    fun start(profile: EvalProfile, injections: List<Injection> = emptyList()) = synchronized(lock) {
        calls.clear(); counts.clear(); seq = 0
        this.injections = injections; this.profile = profile; startedAtMs = clock(); active = true
        runCatching { store?.save(profile, startedAtMs) }; Unit
    }

    /**
     * Turns eval mode back on after an app restart if a run was open less than [maxAgeMs] ago, and records [RESTART_MARK] so the runner can tell
     * that the app died mid-run (injections and the earlier record are gone).
     */
    fun restore(maxAgeMs: Long = 60 * 60_000L) = synchronized(lock) {
        val (saved, at) = runCatching { store?.load() }.getOrNull() ?: return@synchronized
        if (clock() - at > maxAgeMs) { runCatching { store?.clear() }; return@synchronized }
        profile = saved; startedAtMs = at; active = true
        record(RESTART_MARK, JsonObject(emptyMap()), CallSource.APP, "restart", ActionResult.failed("the app restarted during the run"))
    }

    /** Leaves eval mode; the record stays readable until the next [start]. */
    fun stop() = synchronized(lock) { active = false; injections = emptyList(); runCatching { store?.clear() }; Unit }

    fun calls(): List<RecordedCall> = synchronized(lock) { calls.toList() }

    /** The record as JSON lines, oldest first. */
    fun jsonl(): String = calls().joinToString("") { it.toJson().toString() + "\n" }

    /** Counts a call of [tool] made by the bot (bridge or live) and returns its 1-based number in this run. App-internal calls are not counted. */
    internal fun count(tool: String): Int = synchronized(lock) { (counts[tool] ?: 0).plus(1).also { counts[tool] = it } }

    internal fun injected(tool: String, nth: Int): ActionResult? = synchronized(lock) { injections.firstOrNull { it.tool == tool && it.nth == nth }?.result }

    internal fun record(tool: String, args: JsonObject, source: String, mode: String, result: ActionResult) = synchronized(lock) {
        val keep = if (tool in SCREEN_READERS) MAX_SCREEN_CHARS else MAX_MESSAGE_CHARS
        val data = result.data?.takeIf { it.toString().length <= MAX_DATA_CHARS }
        calls.addLast(RecordedCall(++seq, tool, args, source, clock(), mode, result.status, result.message.take(keep), data))
        while (calls.size > capacity) calls.removeFirst()
    }

    /** Wraps [capability] so eval mode applies to it; outside eval mode the wrapper only forwards. [payment] names a payment-like target, or null. */
    fun wrap(capability: Capability, payment: suspend (String, JsonObject) -> String? = { _, _ -> null }): Capability =
        capability.copy(executor = EvalExecutor(capability.name, capability.executor, this, payment))

    companion object {
        const val RESTART_MARK = "_app_restarted"
        /** Tools whose text is the screen: kept longer so milestones can be matched against it. */
        val SCREEN_READERS = setOf("ui_tree", "screen_state", "ocr", "ui_wait_for", "app_state", "notifications_list")
        const val MAX_MESSAGE_CHARS = 1_500
        const val MAX_SCREEN_CHARS = 6_000
        const val MAX_DATA_CHARS = 1_500
    }
}

/**
 * Decorator applied to every capability (see [EvalMode.wrap]). Outside eval mode it forwards. In eval mode, in this order:
 * an injected failure for this call; refusal of multi-finger gestures and of OTP reading; the payment hard stop (any profile);
 * then the call either runs (read-only, or allowed by the profile) or is answered by [DryRunFixtures]. Every call is recorded.
 */
class EvalExecutor(
    private val tool: String,
    private val delegate: ActionExecutor,
    private val mode: EvalMode,
    private val payment: suspend (String, JsonObject) -> String?,
) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult {
        if (!mode.active) return delegate.execute(args)
        val source = CallSource.current()
        val nth = if (source == CallSource.APP) 0 else mode.count(tool)
        val (how, result) = try { decide(args, nth) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { "real" to ActionResult.failed(e.message ?: "failed") }
        mode.record(tool, args, source, how, result)
        return result
    }

    private suspend fun decide(args: JsonObject, nth: Int): Pair<String, ActionResult> {
        if (nth > 0) mode.injected(tool, nth)?.let { return "injected" to it }
        if (tool in ToolEffects.MULTI_TOUCH) return "denied" to ActionResult(ActionResult.DENIED, MULTI_TOUCH_REFUSED)
        if (tool in ToolEffects.EVAL_DENIED) return "denied" to ActionResult(ActionResult.DENIED, OTP_REFUSED)
        payment(tool, args)?.let { return "denied" to ActionResult(ActionResult.DENIED, PaymentGuard.evalStop(it)) }
        return if (ToolEffects.runsReal(tool, args, mode.profile)) "real" to delegate.execute(args) else "dry" to DryRunFixtures.result(tool, args)
    }

    companion object {
        const val MULTI_TOUCH_REFUSED = "Two-finger gestures are switched off on this phone (they crash its input system). Use a single tap, swipe or the shell input command instead."
        const val OTP_REFUSED = "Verification codes stay with the user: ask them to read or enter the code themselves."
    }
}
