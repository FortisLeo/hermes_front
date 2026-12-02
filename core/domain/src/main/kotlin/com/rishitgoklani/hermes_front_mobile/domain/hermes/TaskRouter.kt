package com.rishitgoklani.hermes_front_mobile.domain.hermes

enum class Route { Live, Hermes }

/** [steps] is a rough count of tool steps the request needs; [reason] is one line for the model or the log. */
data class RouteDecision(val route: Route, val steps: Int, val reason: String)

/**
 * Pure heuristic for who should do a request: Gemini Live (fast, one or two tools) or Hermes (long, multi-screen, research, memory, schedules).
 * It is a hint for the model's own judgement and the app's fallback when Live is not available, never a hard gate.
 */
object TaskRouter {
    const val DELEGATE_ABOVE_STEPS = 4
    private val recurring = Regex("""\b(every (day|morning|evening|night|week|month|hour|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|daily|weekly|monthly|recurring|each (day|week|morning)|cron)\b""")
    private val memory = Regex("""\b(remember (that|this|me)|what did i (tell|say|ask)|last time|you told me|my notes from|mcp)\b""")
    private val research = Regex("""\b(research|look up|find out|search (the )?(web|internet|online)|compare|summari[sz]e (the |this )?(article|page|site|website)|best .* (under|for)|reviews? of)\b""")
    private val transaction = Regex("""\b(order|book|reserve|buy|purchase|check ?out|add .* to (my )?cart|apply for|sign ?up|register|fill (in|out)|submit)\b""")
    private val appFlow = Regex("""\b(open|launch|go to)\b.*\b(and|then)\b.*\b(find|search|look|click|tap|type|select|choose|scroll|send|post|play)\b""")
    private val quick = Regex("""\b(what('?s| is) the (time|date|battery)|battery|volume|brightness|torch|flashlight|timer|alarm|mute|unmute|how are you|hello|hi|thanks?|thank you|your (face|mood)|look at|what do you see|who are you|switch (to )?(the )?(eyes|avatar))\b""")
    private val chain = Regex("""\b(and then|then|after that|afterwards|next)\b""")

    fun decide(utterance: String): RouteDecision {
        val t = utterance.lowercase().trim()
        if (t.isEmpty()) return RouteDecision(Route.Live, 0, "nothing to do")
        if (recurring.containsMatchIn(t)) return RouteDecision(Route.Hermes, 6, "scheduled or recurring job: Hermes has cron")
        if (memory.containsMatchIn(t)) return RouteDecision(Route.Hermes, 5, "needs Hermes memory or its MCP tools")
        var steps = 1
        val why = mutableListOf<String>()
        if (transaction.containsMatchIn(t)) { steps += 5; why += "multi-screen transaction" }
        if (research.containsMatchIn(t)) { steps += 4; why += "web research" }
        if (appFlow.containsMatchIn(t)) { steps += 4; why += "app navigation" }
        steps += chain.findAll(t).count() * 2
        if (quick.containsMatchIn(t) && why.isEmpty()) return RouteDecision(Route.Live, 1, "quick single action")
        return if (steps > DELEGATE_ABOVE_STEPS) RouteDecision(Route.Hermes, steps, why.joinToString().ifEmpty { "many steps in a row" })
        else RouteDecision(Route.Live, steps, "a few quick tool calls")
    }
}
