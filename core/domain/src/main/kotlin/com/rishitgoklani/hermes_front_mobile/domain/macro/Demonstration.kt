package com.rishitgoklani.hermes_front_mobile.domain.macro

import com.rishitgoklani.hermes_front_mobile.domain.eval.PaymentGuard
import com.rishitgoklani.hermes_front_mobile.domain.routines.ToolCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Something the user did on the screen, as the accessibility service saw it. */
sealed interface UserAction {
    val pkg: String
    /** A different app or screen came to the front. */
    data class Screen(override val pkg: String) : UserAction
    data class Click(override val pkg: String, val text: String = "", val desc: String = "", val id: String = "", val long: Boolean = false) : UserAction
    /** The content of a text field after an edit. [secret] fields (passwords) are never recorded. */
    data class Typed(override val pkg: String, val text: String, val id: String = "", val secret: Boolean = false) : UserAction
}

/** Which packages are not part of a task: this app, the launcher, the system bars and the keyboard. */
data class DemoSurroundings(val own: String, val launchers: Set<String> = emptySet(), val ignored: Set<String> = emptySet())

/** What is being taught right now. [notes] says what was deliberately left out, in plain words. */
data class Lesson(val name: String, val steps: List<ToolCall> = emptyList(), val notes: List<String> = emptyList(), val stoppedAtPayment: Boolean = false)

/**
 * Use case: teach by showing. While a lesson is open, the user's own taps and typing become macro steps (open the app, wait for the label, tap it,
 * type) that `macro_play` replays. Passwords, PINs and codes are never recorded, and recording stops at anything that would spend money.
 */
class Demonstration(private val macros: MacroRecorder, private val surroundings: () -> DemoSurroundings) {
    private val _lesson = MutableStateFlow<Lesson?>(null)
    val lesson: StateFlow<Lesson?> = _lesson
    /** The app the steps are currently inside; null until the user opens one (from home or from this app). */
    private var current: String? = null
    private var typingField: String? = null

    val teaching: Boolean get() = _lesson.value != null

    @Synchronized fun start(name: String): Boolean {
        val n = name.trim()
        if (n.isEmpty()) return false
        current = null; typingField = null
        _lesson.value = Lesson(n)
        return true
    }

    /** Saves the lesson as a macro; null when nothing was being taught or nothing was recorded. */
    @Synchronized fun finish(): Lesson? {
        val l = _lesson.value ?: return null
        _lesson.value = null
        if (l.steps.isEmpty()) return null
        macros.save(l.name, l.steps)
        return l
    }

    @Synchronized fun discard() { _lesson.value = null }

    @Synchronized fun on(a: UserAction) {
        val l = _lesson.value ?: return
        if (l.stoppedAtPayment || l.steps.size >= MAX_STEPS) return
        val s = surroundings()
        if (a.pkg.isBlank() || a.pkg in s.ignored) return
        // Home and this app are the way into a task, not part of it: what follows them is an app being opened.
        if (a.pkg == s.own || a.pkg in s.launchers) { current = null; typingField = null; return }
        when (a) {
            is UserAction.Screen -> if (current != a.pkg) {
                if (current == null) add(ToolCall("app_open", buildJsonObject { put("name", a.pkg) }))
                current = a.pkg; typingField = null
            }
            is UserAction.Click -> click(a)
            is UserAction.Typed -> type(a)
        }
    }

    private fun click(a: UserAction.Click) {
        current = a.pkg; typingField = null
        val label = a.text.ifBlank { a.desc }.trim()
        PaymentGuard.match(label)?.let {
            _lesson.value = _lesson.value?.copy(stoppedAtPayment = true)
            note("Stopped before \"$label\": paying is always done by you."); return
        }
        if (label.isEmpty() && a.id.isBlank()) { note("One tap had no label, so it could not be learned."); return }
        if (label.isNotEmpty()) add(ToolCall("ui_wait_for", buildJsonObject { put("text", label.take(MAX_LABEL)) }))
        add(ToolCall("ui_click", buildJsonObject {
            when {
                a.text.isNotBlank() -> put("text", a.text.take(MAX_LABEL))
                a.desc.isNotBlank() -> put("desc", a.desc.take(MAX_LABEL))
                else -> put("id", a.id.substringAfter(":id/"))
            }
            if (a.long) put("long", true)
        }))
    }

    private fun type(a: UserAction.Typed) {
        current = a.pkg
        if (a.secret || SECRET.containsMatchIn(a.id)) { note("A password or code was typed and not recorded."); return }
        val field = a.pkg + "/" + a.id
        val step = ToolCall("ui_type", buildJsonObject { put("text", a.text) })
        val l = _lesson.value ?: return
        // Each keystroke reports the whole field again: keep only the latest text.
        if (typingField == field && l.steps.lastOrNull()?.tool == "ui_type") _lesson.value = l.copy(steps = l.steps.dropLast(1) + step)
        else add(step)
        typingField = field
    }

    private fun add(step: ToolCall) { _lesson.value = _lesson.value?.let { it.copy(steps = it.steps + step) } }
    private fun note(text: String) { _lesson.value = _lesson.value?.let { if (text in it.notes) it else it.copy(notes = it.notes + text) } }

    companion object {
        const val MAX_STEPS = 100
        private const val MAX_LABEL = 80
        private val SECRET = Regex("(?i)(password|passcode|\\bpin\\b|_pin|pin_|otp|cvv)")
    }
}
