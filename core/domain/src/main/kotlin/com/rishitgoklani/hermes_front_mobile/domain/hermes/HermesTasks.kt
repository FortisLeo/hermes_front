package com.rishitgoklani.hermes_front_mobile.domain.hermes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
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
import kotlin.coroutines.coroutineContext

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

/** What a task still owes the user, as state rather than only as a stream, so an outcome cannot be lost between two listeners. */
interface TaskNews {
    val events: Flow<TaskEvent>
    /** Questions and outcomes nobody has told the user yet, oldest first. */
    fun pending(): List<TaskEvent>
    /** Claims [event] as told. True only for the one caller that takes it, so it is announced once. */
    fun heard(event: TaskEvent): Boolean
    /** The user said something: only after this may a waiting question be answered. */
    fun userSpoke()
}

/** A task that was still open when its state was last saved. */
data class OpenTask(val id: String, val goal: String, val startedAt: Long)

/** Port: remembers which tasks are open, so a killed app can say their result was lost instead of forgetting them. */
interface TaskJournal {
    fun save(open: List<OpenTask>)
    fun load(): List<OpenTask>
}

/**
 * Use case: hand a long job to Hermes and keep the conversation free. Each task has its own Hermes session, a timeout, and can be cancelled.
 * [events] carries progress, questions and the outcome; [tasks] is the live list for the UI and `app_state`; [pending] is what the user has not been told yet.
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
    /** How long a question waits for the user before the task is given up, so forgotten questions do not block new tasks. */
    private val answerTimeoutMs: Long = 30 * 60_000L,
    private val journal: TaskJournal? = null,
) : TaskNews {
    private val _tasks = MutableStateFlow<List<HermesTask>>(emptyList())
    val tasks: StateFlow<List<HermesTask>> = _tasks
    private val _events = MutableSharedFlow<TaskEvent>(extraBufferCapacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val events: SharedFlow<TaskEvent> = _events

    /** Guards the maps below and every status change, so a cancel can never be overwritten by a result that lands at the same moment. */
    private val lock = Any()
    private val jobs = HashMap<String, Job>()
    private val untold = LinkedHashMap<String, TaskEvent>()
    /** Waiting tasks the user has spoken after. */
    private val answerable = HashSet<String>()

    val busy: Boolean get() = _tasks.value.any { it.status == TaskStatus.Running }

    /** The open task already doing [goal] (same words, ignoring case and punctuation), or null. */
    fun activeFor(goal: String): HermesTask? = normal(goal).let { g -> if (g.isEmpty()) null else _tasks.value.firstOrNull { it.active && normal(it.goal) == g } }

    private fun normal(goal: String) = goal.lowercase().replace(NOT_WORDS, " ").trim()

    /** Starts [goal] and returns the task id; asking again for a goal that is still open returns that task instead of starting a second one. Fails when too many tasks are open or the goal is empty. */
    fun start(goal: String): Result<String> {
        unavailable()?.let { return Result.failure(IllegalStateException(it)) }
        if (goal.isBlank()) return Result.failure(IllegalArgumentException("Say what Hermes should do"))
        val id = synchronized(lock) {
            activeFor(goal)?.let { return Result.success(it.id) }
            if (_tasks.value.count { it.active } >= maxActive) return Result.failure(IllegalStateException("Hermes already has $maxActive tasks running"))
            newId().also { new -> _tasks.update { trim(it + HermesTask(new, goal.trim(), startedAt = clock())) }; persist() }
        }
        launch(id, HermesTaskPrompt.start(goal))
        return Result.success(id)
    }

    /** The user's answer to a question Hermes asked. Refused until the user has actually said something since the question. */
    fun reply(id: String, message: String): Result<Unit> {
        synchronized(lock) {
            val t = get(id) ?: return Result.failure(IllegalArgumentException("No task $id"))
            if (t.status != TaskStatus.NeedsUser) return Result.failure(IllegalStateException("Hermes is not waiting for an answer on $id"))
            if (message.isBlank()) return Result.failure(IllegalArgumentException("Pass the user's answer in message"))
            if (id !in answerable) return Result.failure(IllegalStateException(NOT_ANSWERED))
            jobs.remove(id)?.cancel(); answerable -= id; untold -= id
            update(id) { it.copy(status = TaskStatus.Running, step = "continuing", result = "") }
        }
        launch(id, HermesTaskPrompt.reply(message))
        return Result.success(Unit)
    }

    fun cancel(id: String): Boolean = synchronized(lock) {
        if (get(id)?.active != true) return false
        jobs.remove(id)?.cancel()
        answerable -= id; untold -= id
        update(id) { it.copy(status = TaskStatus.Cancelled, step = "") }
        persist()
        true
    }

    /** The kill switch stops every task. */
    fun cancelAll() { _tasks.value.filter { it.active }.forEach { cancel(it.id) } }

    /** After a restart: tasks the last run left open are reported as failed (their outcome cannot be known), never silently forgotten. */
    fun recover() {
        val lost = runCatching { journal?.load() }.getOrNull().orEmpty()
        if (lost.isEmpty()) return
        val news = synchronized(lock) {
            lost.filter { get(it.id) == null }.map { o ->
                _tasks.update { trim(it + HermesTask(o.id, o.goal, TaskStatus.Failed, result = LOST, startedAt = o.startedAt)) }
                TaskEvent.Failed(o.id, LOST).also { untold[o.id] = it }
            }.also { persist() }
        }
        news.forEach { _events.tryEmit(it) }
    }

    fun get(id: String): HermesTask? = _tasks.value.firstOrNull { it.id == id }

    override fun pending(): List<TaskEvent> = synchronized(lock) { untold.values.toList() }

    override fun heard(event: TaskEvent): Boolean = synchronized(lock) { if (untold[event.id] == event) { untold.remove(event.id); true } else false }

    override fun userSpoke(): Unit = synchronized(lock) { _tasks.value.filter { it.status == TaskStatus.NeedsUser }.forEach { answerable += it.id } }

    /** A short answer for the model: one task; without an id every open task, or else the latest. */
    fun describe(id: String?): String {
        if (id == null) _tasks.value.filter { it.active }.takeIf { it.size > 1 }?.let { open -> return open.joinToString(". ") { "${describe(it)} (job: ${it.goal.take(60)})" } }
        val t = id?.let(::get) ?: _tasks.value.lastOrNull { it.active } ?: _tasks.value.lastOrNull() ?: return "No Hermes tasks yet."
        return describe(t)
    }

    private fun describe(t: HermesTask): String = when (t.status) {
        TaskStatus.Running -> "Task ${t.id} is running" + if (t.step.isNotBlank()) " (latest: ${t.step})" else ""
        TaskStatus.NeedsUser -> "Task ${t.id} is waiting for the user: ${t.result}"
        TaskStatus.Done -> "Task ${t.id} finished: ${t.result}"
        TaskStatus.Failed -> "Task ${t.id} failed: ${t.result}"
        TaskStatus.Cancelled -> "Task ${t.id} was cancelled"
    }

    /** Every phone action Hermes makes through the bridge lands here; the newest running task shows it as its latest step. */
    fun noteCall(tool: String, args: JsonObject) {
        val phrase = StepNarrator.say(tool, args) ?: return
        val id = synchronized(lock) {
            val running = _tasks.value.lastOrNull { it.status == TaskStatus.Running } ?: return
            if (phrase == running.step) return
            update(running.id) { it.copy(step = phrase) }
            running.id
        }
        _events.tryEmit(TaskEvent.Progress(id, "Hermes $phrase."))
    }

    private fun update(id: String, f: (HermesTask) -> HermesTask) = _tasks.update { list -> list.map { if (it.id == id) f(it) else it } }

    /** The list keeps every open task and the last finished ones. */
    private fun trim(list: List<HermesTask>): List<HermesTask> {
        var excess = list.count { !it.active } - KEEP_FINISHED
        return list.filter { it.active || excess-- <= 0 }
    }

    private fun persist() { runCatching { journal?.save(_tasks.value.filter { it.active }.map { OpenTask(it.id, it.goal, it.startedAt) }) } }

    private fun launch(id: String, prompt: String) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val me = coroutineContext[Job]
            val text = StringBuilder()
            try {
                withTimeout(timeoutMs) { gateway.run("deskbot-task-$id", prompt).collect { text.append(it) } }
                val p = HermesReply.parse(text.toString())
                when {
                    p is HermesReply.Parsed.Question -> settle(id, me, TaskStatus.NeedsUser, p.text.ifBlank { "Should Hermes go ahead?" }) { TaskEvent.Question(id, it) }
                    p.text.isBlank() -> settle(id, me, TaskStatus.Failed, "Hermes ended without saying what happened") { TaskEvent.Failed(id, it) }
                    else -> settle(id, me, TaskStatus.Done, p.text) { TaskEvent.Finished(id, it) }
                }
            } catch (e: TimeoutCancellationException) {
                settle(id, me, TaskStatus.Failed, "it took longer than ${timeoutMs / 60_000} minutes") { TaskEvent.Failed(id, it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                settle(id, me, TaskStatus.Failed, e.message ?: "Hermes could not be reached") { TaskEvent.Failed(id, it) }
            }
        }
        synchronized(lock) {
            if (get(id)?.status != TaskStatus.Running) { job.cancel(); return }   // cancelled before it could start
            jobs[id] = job
        }
        job.start()
    }

    /** Records how a run ended, unless the task was cancelled or restarted meanwhile. */
    private suspend fun settle(id: String, me: Job?, status: TaskStatus, text: String, event: (String) -> TaskEvent) {
        val e = synchronized(lock) {
            if (get(id)?.status != TaskStatus.Running || jobs[id] !== me) return
            val e = event(text)
            update(id) { it.copy(status = status, result = text, step = "") }; _tasks.update(::trim)
            untold[id] = e; answerable -= id
            if (status == TaskStatus.NeedsUser) jobs[id] = scope.launch { delay(answerTimeoutMs); expire(id) } else jobs.remove(id)
            persist()
            e
        }
        _events.emit(e)
    }

    private fun expire(id: String) {
        val e = synchronized(lock) {
            if (get(id)?.status != TaskStatus.NeedsUser) return
            val reason = "nobody answered its question in ${answerTimeoutMs / 60_000} minutes, so it stopped"
            jobs.remove(id); answerable -= id
            update(id) { it.copy(status = TaskStatus.Failed, result = reason, step = "") }
            TaskEvent.Failed(id, reason).also { untold[id] = it; persist() }
        }
        _events.tryEmit(e)
    }

    companion object {
        const val NOT_ANSWERED = "The user has not answered yet. Ask them Hermes' question, wait for what they say, then pass that on."
        const val LOST = "the app restarted while Hermes was working on it, so its result was lost. Offer to run it again"
        private const val KEEP_FINISHED = 20
        private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")
    }
}
