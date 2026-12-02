package com.rishitgoklani.hermes_front_mobile.domain.hermes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Port: runs one delegated task in its own Hermes session (so follow-ups keep context) and streams the reply text. */
fun interface HermesTaskGateway { fun run(sessionId: String, prompt: String): Flow<String> }

enum class TaskStatus { Running, NeedsUser, Done, Failed, Cancelled }

/** One task handed to Hermes. [step] is the latest thing Hermes did on the phone; [result] the speakable outcome or the question. */
data class HermesTask(val id: String, val goal: String, val status: TaskStatus = TaskStatus.Running, val step: String = "", val result: String = "", val startedAt: Long = 0L) {
    val active: Boolean get() = status == TaskStatus.Running || status == TaskStatus.NeedsUser
    /** Short chip text: "Hermes is working: tapped Search". */
    fun label(): String = when (status) {
        TaskStatus.Running -> if (step.isBlank()) "Hermes is working…" else "Hermes: $step"
        TaskStatus.NeedsUser -> "Hermes needs your answer"
        TaskStatus.Done -> "Hermes finished"
        TaskStatus.Failed -> "Hermes could not finish"
        TaskStatus.Cancelled -> "Task cancelled"
    }
}

/** What a task tells the conversation. Progress is background chatter; the rest is worth interrupting for. */
sealed interface TaskEvent {
    val id: String
    data class Progress(override val id: String, val text: String) : TaskEvent
    data class Question(override val id: String, val text: String) : TaskEvent
    data class Finished(override val id: String, val summary: String) : TaskEvent
    data class Failed(override val id: String, val reason: String) : TaskEvent
}

/** Turns a phone action Hermes took into a short spoken-style phrase ("opened Chrome"); null for chatter not worth a note. */
object StepNarrator {
    private fun JsonObject.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { (this[it] as? JsonPrimitive)?.contentOrNull?.takeIf { v -> v.isNotBlank() } }

    fun say(tool: String, args: JsonObject): String? {
        val name = tool.removePrefix("deskbot_")
        return when (name) {
            "app_open" -> "opened ${args.text("name", "app", "package") ?: "an app"}"
            "intent_start" -> "opened a link or app"
            "ui_click" -> "tapped ${args.text("text", "desc", "id")?.let { "'$it'" } ?: "the screen"}"
            "ui_type" -> "typed some text"
            "ui_swipe" -> "scrolled"
            "ui_global" -> "pressed ${args.text("action") ?: "a system button"}"
            "ui_wait_for" -> "waited for the screen"
            "ui_tree", "screen_state", "screenshot" -> "read the screen"
            "http_request" -> "looked something up online"
            "shell" -> "ran a command"
            "time_now", "app_state", "battery" -> null
            else -> "used ${name.replace('_', ' ')}"
        }
    }
}

/** Hermes ends a reply with a line starting [MARKER] when it needs the user (an answer, a choice, a go-ahead such as before paying). */
object HermesReply {
    const val MARKER = "NEED_USER:"
    sealed interface Parsed { val text: String
        data class Done(override val text: String) : Parsed
        data class Question(override val text: String) : Parsed }

    fun parse(raw: String): Parsed {
        val line = raw.lines().lastOrNull { it.trim().startsWith(MARKER) }
        if (line != null) return Parsed.Question(speakable(line.trim().removePrefix(MARKER)))
        return Parsed.Done(speakable(raw))
    }

    /** One or two short sentences with no markdown, so the voice can read it. */
    fun speakable(text: String, max: Int = 500): String {
        val plain = text.replace(Regex("[*_`#>]+"), "").replace(Regex("\\s+"), " ").trim()
        return if (plain.length <= max) plain else plain.take(max).substringBeforeLast(' ') + "…"
    }
}

/** The briefing wrapped around a delegated task, so Hermes knows who is asking and keeps to the safety rules. */
object HermesTaskPrompt {
    fun start(goal: String) = """
        [Deskbot delegated task] The Deskbot voice assistant handed you this job for the user. Do it with your deskbot phone tools and skills.
        Rules: Never tap Pay, Place order, Buy now or Confirm payment, never enter a UPI PIN or OTP, and never use otp_latest to finish a payment: stop at the checkout screen and ask. When you need the user (a missing detail, a choice, or a go-ahead), end your reply with one line starting "$MARKER" followed by one short question. Otherwise finish with one to three short sentences that can be read aloud: no markdown, no lists, no ids. If a step fails, try another way once, then say plainly what went wrong.
        Task: ${goal.trim()}
    """.trimIndent()

    fun reply(message: String) = "The user answered: ${message.trim()}\nContinue the task under the same rules."
    private const val MARKER = HermesReply.MARKER
}

/**
 * Use case: hand a long job to Hermes and keep the conversation free. Each task has its own Hermes session, a timeout, and can be cancelled.
 * [events] carries progress, questions and the outcome; [tasks] is the live list for the UI and `app_state`.
 */
class DelegateToHermes(
    private val gateway: HermesTaskGateway,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 15 * 60_000L,
    private val maxActive: Int = 3,
    private val newId: () -> String = { java.util.UUID.randomUUID().toString().take(8) },
    /** Why nothing can be handed over right now (Hermes not set up), or null. */
    private val unavailable: () -> String? = { null },
) {
    private val _tasks = MutableStateFlow<List<HermesTask>>(emptyList())
    val tasks: StateFlow<List<HermesTask>> = _tasks
    private val _events = MutableSharedFlow<TaskEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<TaskEvent> = _events
    private val jobs = HashMap<String, Job>()

    val busy: Boolean get() = _tasks.value.any { it.status == TaskStatus.Running }

    /** Starts [goal]; returns the new task id, or null with [refusal] set when too many tasks are running or the goal is empty. */
    fun start(goal: String): Result<String> {
        unavailable()?.let { return Result.failure(IllegalStateException(it)) }
        if (goal.isBlank()) return Result.failure(IllegalArgumentException("Say what Hermes should do"))
        if (_tasks.value.count { it.active } >= maxActive) return Result.failure(IllegalStateException("Hermes already has $maxActive tasks running"))
        val id = newId()
        _tasks.update { (it + HermesTask(id, goal.trim(), startedAt = clock())).takeLast(20) }
        launch(id, HermesTaskPrompt.start(goal))
        return Result.success(id)
    }

    /** The user's answer to a question Hermes asked. */
    fun reply(id: String, message: String): Result<Unit> {
        val t = get(id) ?: return Result.failure(IllegalArgumentException("No task $id"))
        if (t.status != TaskStatus.NeedsUser) return Result.failure(IllegalStateException("Hermes is not waiting for an answer on $id"))
        if (message.isBlank()) return Result.failure(IllegalArgumentException("Pass the user's answer in message"))
        update(id) { it.copy(status = TaskStatus.Running, step = "continuing") }
        launch(id, HermesTaskPrompt.reply(message))
        return Result.success(Unit)
    }

    fun cancel(id: String): Boolean {
        val t = get(id) ?: return false
        if (!t.active) return false
        jobs.remove(id)?.cancel()
        update(id) { it.copy(status = TaskStatus.Cancelled, step = "") }
        return true
    }

    /** The kill switch stops every task. */
    fun cancelAll() { _tasks.value.filter { it.active }.forEach { cancel(it.id) } }

    fun get(id: String): HermesTask? = _tasks.value.firstOrNull { it.id == id }

    /** A short answer for the model: one task, or the latest. */
    fun describe(id: String?): String {
        val t = id?.let(::get) ?: _tasks.value.lastOrNull() ?: return "No Hermes tasks yet."
        return when (t.status) {
            TaskStatus.Running -> "Task ${t.id} is running" + if (t.step.isNotBlank()) " (latest: ${t.step})" else ""
            TaskStatus.NeedsUser -> "Task ${t.id} is waiting for the user: ${t.result}"
            TaskStatus.Done -> "Task ${t.id} finished: ${t.result}"
            TaskStatus.Failed -> "Task ${t.id} failed: ${t.result}"
            TaskStatus.Cancelled -> "Task ${t.id} was cancelled"
        }
    }

    /** Every phone action Hermes makes through the bridge lands here; the newest running task shows it as its latest step. */
    fun noteCall(tool: String, args: JsonObject) {
        val running = _tasks.value.lastOrNull { it.status == TaskStatus.Running } ?: return
        val phrase = StepNarrator.say(tool, args) ?: return
        if (phrase == running.step) return
        update(running.id) { it.copy(step = phrase) }
        _events.tryEmit(TaskEvent.Progress(running.id, "Hermes $phrase."))
    }

    private fun update(id: String, f: (HermesTask) -> HermesTask) = _tasks.update { list -> list.map { if (it.id == id) f(it) else it } }

    private fun launch(id: String, prompt: String) {
        jobs[id]?.cancel()
        jobs[id] = scope.launch {
            val text = StringBuilder()
            try {
                withTimeout(timeoutMs) { gateway.run("deskbot-task-$id", prompt).collect { text.append(it) } }
                when (val p = HermesReply.parse(text.toString())) {
                    is HermesReply.Parsed.Question -> { update(id) { it.copy(status = TaskStatus.NeedsUser, result = p.text, step = "") }; _events.emit(TaskEvent.Question(id, p.text)) }
                    is HermesReply.Parsed.Done -> { val s = p.text.ifBlank { "Hermes finished." }; update(id) { it.copy(status = TaskStatus.Done, result = s, step = "") }; _events.emit(TaskEvent.Finished(id, s)) }
                }
            } catch (e: TimeoutCancellationException) {
                fail(id, "it took longer than ${timeoutMs / 60_000} minutes")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(id, e.message ?: "Hermes could not be reached")
            }
        }
    }

    private suspend fun fail(id: String, reason: String) {
        update(id) { it.copy(status = TaskStatus.Failed, result = reason, step = "") }
        _events.emit(TaskEvent.Failed(id, reason))
    }
}
