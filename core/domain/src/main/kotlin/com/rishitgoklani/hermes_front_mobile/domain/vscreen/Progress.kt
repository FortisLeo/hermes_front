package com.rishitgoklani.hermes_front_mobile.domain.vscreen

import com.rishitgoklani.hermes_front_mobile.domain.eval.CallSource

/** A short plan and how far it has got. */
data class TaskProgress(val plan: List<String> = emptyList(), val done: Int = 0, val note: String = "") {
    /** One line for the preview window, or null when there is nothing to show. */
    fun brief(): String? = when {
        plan.isEmpty() -> note.ifEmpty { null }
        done >= plan.size -> "All ${plan.size} steps done" + if (note.isEmpty()) "" else ": $note"
        else -> "Step ${done + 1} of ${plan.size}: " + note.ifEmpty { plan[done] }
    }

    fun announcePlan(): String = "Here is my plan: ${plan.joinToString(", then ") { it.trimEnd('.') }}."

    fun announceStep(): String = when {
        plan.isEmpty() -> note.trimEnd('.') + "."
        else -> "Step $done of ${plan.size} done" + (if (note.isEmpty()) "." else ": ${note.trimEnd('.')}.") +
            (plan.getOrNull(done)?.let { " Next, ${it.trimEnd('.')}." } ?: "")
    }

    companion object {
        const val MAX_STEPS = 8
        const val MAX_STEP_CHARS = 80
        const val MAX_NOTE_CHARS = 120

        /** Steps from the model: trimmed, blank ones dropped, bounded so that they stay speakable. */
        fun steps(raw: List<String>): List<String> = raw.map { clean(it, MAX_STEP_CHARS) }.filter { it.isNotEmpty() }.take(MAX_STEPS)
        fun clean(text: String, max: Int): String = text.replace(Regex("\\s+"), " ").trim().take(max)
    }
}

/** Port: says a progress line aloud to the user. The implementation stays quiet while a conversation is using the speaker. */
fun interface ProgressVoice { fun say(text: String) }

/**
 * Plan, then progress. The plan and each finished step go to the preview window and back to the model. In a live conversation the model
 * says them itself; when Hermes works over the bridge nobody would hear it, so the app speaks them, at most one every [minGapMs] (the plan
 * and the last step are always said). A model that goes quiet for [quietActions] actions is reminded to report.
 */
class ProgressReporter(
    private val session: VirtualScreenSession,
    private val voice: ProgressVoice,
    private val clock: () -> Long = System::currentTimeMillis,
    private val minGapMs: Long = 8_000,
    private val quietActions: Int = 5,
) {
    private var spokenAt: Long? = null
    private var silent = 0

    /** A task starts with [plan] (may be empty). Returns the line for the model, or null. */
    suspend fun planned(plan: List<String>): String? {
        val steps = TaskProgress.steps(plan)
        if (steps.isEmpty()) return null
        silent = 0
        val progress = TaskProgress(steps)
        session.update { it.copy(progress = progress) }
        return tell(progress.announcePlan(), always = true)
    }

    /** An action succeeded; [stepDone] and [note] are what the model reported with it. */
    suspend fun acted(stepDone: Int?, note: String): String? {
        val before = session.state.value.progress
        val said = TaskProgress.clean(note, TaskProgress.MAX_NOTE_CHARS)
        val done = stepDone?.takeIf { before.plan.isNotEmpty() }?.coerceIn(0, before.plan.size)
        if (done == null && said.isEmpty()) {
            if (++silent < quietActions) return null
            silent = 0
            return "You have not told the user anything for a while: give them a one line update."
        }
        silent = 0
        val now = before.copy(done = done ?: before.done, note = said)
        session.update { it.copy(progress = now) }
        val finished = now.plan.isNotEmpty() && now.done == now.plan.size && before.done != now.done
        return tell(if (done != null) now.announceStep() else "$said.".replace("..", "."), always = finished)
    }

    private suspend fun tell(line: String, always: Boolean): String {
        if (CallSource.current() == CallSource.LIVE) return "Say to the user in one short line: $line"
        val now = clock()
        if (CallSource.current() == CallSource.BRIDGE && (always || spokenAt.let { it == null || now - it >= minGapMs })) { spokenAt = now; voice.say(line) }
        return "Progress: $line"
    }
}
