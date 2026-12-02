package com.rishitgoklani.hermes_front_mobile.domain.messaging

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.eval.CallSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Decorator for `sms_send` when a model asks (Hermes over the bridge, or Gemini Live). `confirm=true` alone is not trusted: a model can set it
 * in the same turn as the request. A message is only sent when the very same number and text were held back before and at least [minAnswerMs]
 * passed since, which is the time the user needs to hear it and say yes (the hold lasts 2 minutes; the bridge does not say which conversation asked, so an identical retry inside it counts as that answer). Calls the app makes itself (a routine the user set up) pass through.
 */
class SmsConfirmGate(
    private val delegate: ActionExecutor,
    private val clock: () -> Long = System::currentTimeMillis,
    private val minAnswerMs: Long = 4_000,
    private val ttlMs: Long = 2 * 60_000L,
) : ActionExecutor {
    private val held = HashMap<String, Long>()

    override suspend fun execute(args: JsonObject): ActionResult {
        if (CallSource.current() == CallSource.APP) return delegate.execute(args)
        fun text(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val to = text("to").filter { it.isDigit() || it == '+' }
        val message = text("text").trim()
        val key = "$to\n$message"
        val now = clock()
        val allowed = synchronized(held) {
            held.values.removeAll { now - it > ttlMs }
            val since = held[key]
            when {
                since != null && text("confirm") == "true" && now - since >= minAnswerMs -> { held.remove(key); true }
                else -> { if (since == null) held[key] = now; false }
            }
        }
        return if (allowed) delegate.execute(args)
        else ActionResult(ActionResult.DENIED, "Not sent yet. Tell the user it goes to $to and says: \"$message\". Ask whether to send it, wait for their answer, and only after a yes call sms_send again with the same to and text and confirm=true.")
    }
}
