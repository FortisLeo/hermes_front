package com.rishitgoklani.hermes_front_mobile.domain.hermes

import com.rishitgoklani.hermes_front_mobile.domain.appstate.AppStateProvider
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.live.LiveToolDecl
import com.rishitgoklani.hermes_front_mobile.domain.live.LocalTool
import com.rishitgoklani.hermes_front_mobile.domain.face.Reaction
import com.rishitgoklani.hermes_front_mobile.domain.notifications.NotificationPoster
import com.rishitgoklani.hermes_front_mobile.domain.SpeechSynthesizer
import com.rishitgoklani.hermes_front_mobile.domain.presence.QuietContextPort
import com.rishitgoklani.hermes_front_mobile.domain.presence.QuietPolicy
import com.rishitgoklani.hermes_front_mobile.domain.presence.Urgency
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * `hermes_task`: how the live conversation hands a long job to Hermes and follows it up. Declared non-blocking: the call is accepted at once with a task id,
 * and progress, questions and the outcome come back later as notes and messages (see RunLiveSession's task events).
 */
object HermesTaskTool {
    const val NAME = "hermes_task"
    private const val SCHEMA = """{"type":"object","properties":{"task":{"type":"string","description":"For start: the user's goal in their own words plus every detail you collected (which app, what to find, limits such as price). Hermes cannot ask you for more while it works."},"mode":{"type":"string","enum":["start","reply","status","cancel"],"description":"start (default) hands over a new task; reply passes the user's answer to a question Hermes asked; status; cancel."},"task_id":{"type":"string","description":"For reply, status and cancel: the id returned by start."},"message":{"type":"string","description":"For reply: what the user answered, in their words."}}}"""
    private const val DESCRIPTION = "Hand a long or multi-step job to Hermes, the other agent on this phone, and keep talking while it works: ordering or booking in apps, forms across screens, web research, anything needing Hermes' memory, scheduled or recurring jobs, or more than about four tool steps. Returns a task id at once; Hermes' questions and its result arrive later as messages from the app. Never ask Hermes to pay: payment always needs the user's yes first."

    fun create(delegate: DelegateToHermes): LocalTool = LocalTool(LiveToolDecl(NAME, DESCRIPTION, SCHEMA, nonBlocking = true)) { args -> handle(delegate, args) }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    fun handle(delegate: DelegateToHermes, args: JsonObject): ActionResult {
        val id = args.str("task_id")
        return when (val mode = args.str("mode").ifEmpty { "start" }) {
            "start" -> delegate.start(args.str("task")).fold(
                { ActionResult(ActionResult.ACCEPTED, "Hermes is on it. Tell the user in one short line and keep talking; its result will arrive as a message.", buildJsonObject { put("task_id", it) }) },
                { ActionResult.failed(it.message ?: "could not start") })
            "reply" -> delegate.reply(id, args.str("message")).fold({ ActionResult(ActionResult.ACCEPTED, "Passed the answer to Hermes.", buildJsonObject { put("task_id", id) }) }, { ActionResult.failed(it.message ?: "could not reply") })
            "status" -> ActionResult.completed(delegate.describe(id.ifEmpty { null }))
            "cancel" -> if (delegate.cancel(id.ifEmpty { delegate.tasks.value.lastOrNull { it.active }?.id.orEmpty() })) ActionResult.completed("Cancelled.") else ActionResult.failed("No running task to cancel")
            else -> ActionResult.failed("Unknown mode '$mode': use start, reply, status or cancel")
        }
    }

    /** What a task event says to the model, tagged so it is clearly not the user speaking. */
    fun note(e: TaskEvent): String = when (e) {
        is TaskEvent.Progress -> "[hermes task ${e.id}] ${e.text}"
        is TaskEvent.Question -> "[hermes task ${e.id} needs the user] Hermes asks: ${e.text} Ask the user this in your own words, then call hermes_task with mode=reply, task_id=${e.id} and their answer."
        is TaskEvent.Finished -> "[hermes task ${e.id} finished] ${e.summary} Tell the user the outcome briefly."
        is TaskEvent.Failed -> "[hermes task ${e.id} failed] ${e.reason}. Tell the user plainly and offer a next step."
    }

    /** Progress is background chatter (silent note); questions and outcomes are worth speaking about. */
    fun speak(e: TaskEvent): Boolean = e !is TaskEvent.Progress
}

/** app_state "tasks": what Hermes is doing for the user right now. */
class TasksStateProvider(private val delegate: DelegateToHermes) : AppStateProvider {
    override val section = "tasks"
    override suspend fun snapshot(): JsonObject = buildJsonObject {
        put("running", delegate.busy)
        put("tasks", buildJsonArray { delegate.tasks.value.takeLast(5).forEach { t -> add(buildJsonObject { put("id", t.id); put("goal", t.goal.take(120)); put("status", t.status.name.lowercase()); if (t.step.isNotBlank()) put("step", t.step); if (t.result.isNotBlank()) put("result", t.result.take(200)) }) } })
    }
    override val changes: Flow<String> = delegate.tasks.map { list ->
        val a = list.filter { it.active }
        when { a.isEmpty() -> "Hermes has no task running."; else -> "Hermes is working on: ${a.joinToString("; ") { it.goal.take(60) + if (it.status == TaskStatus.NeedsUser) " (waiting for the user)" else "" }}." }
    }.distinctUntilChanged()
}

/**
 * Reverse direction: when a task ends and no live conversation is open, the user still hears about it: a notification, a face reaction,
 * and a spoken summary when the app is in front and nothing (call, DND, sleep) asks for quiet.
 */
class HermesTaskAnnouncer(
    private val scope: CoroutineScope,
    private val events: Flow<TaskEvent>,
    private val liveOpen: () -> Boolean,
    private val foreground: () -> Boolean,
    private val quiet: QuietContextPort,
    private val poster: NotificationPoster,
    private val speaker: SpeechSynthesizer,
    private val react: (Reaction) -> Unit,
) {
    fun start() { scope.launch { events.collect { e -> if (HermesTaskTool.speak(e) && !liveOpen()) announce(e) } } }

    private suspend fun announce(e: TaskEvent) {
        val (title, text, reaction) = when (e) {
            is TaskEvent.Finished -> Triple("Hermes finished", e.summary, Reaction.Nod)
            is TaskEvent.Failed -> Triple("Hermes could not finish", e.reason, Reaction.Sigh)
            is TaskEvent.Question -> Triple("Hermes needs you", e.text, Reaction.Glance)
            is TaskEvent.Progress -> return
        }
        poster.post(title, text)
        react(reaction)
        if (foreground() && QuietPolicy.allows(Urgency.Normal, quiet.current())) speaker.enqueue(text)
    }
}
