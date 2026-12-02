package com.rishitgoklani.hermes_front_mobile.domain.root

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionExecutor
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object RootMessages {
    /** Short and speakable: the model says it as it is. */
    const val NEEDS_ROOT = "That needs a rooted phone, and this one is not rooted."

    fun needsRoot(detail: String = ""): ActionResult =
        ActionResult(ActionResult.FAILED, if (detail.isBlank()) NEEDS_ROOT else "$NEEDS_ROOT $detail", buildJsonObject { put("needs_root", true) })
}

/** Decorator: refuses a root-only tool on a phone without root, before the real executor sees the call. */
class RootRequiredExecutor(private val delegate: ActionExecutor, private val root: RootAccess) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult = if (root.isRooted()) delegate.execute(args) else RootMessages.needsRoot()
}

/** Strategy: the root way when the phone has root, the public-API way when it does not. */
class RootLadderExecutor(private val rooted: ActionExecutor, private val unrooted: ActionExecutor, private val root: RootAccess) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult = if (root.isRooted()) rooted.execute(args) else unrooted.execute(args)
}

/** Decorator: an Android API this phone's version does not have fails the call instead of crashing the app. */
class PlatformGuardExecutor(private val delegate: ActionExecutor) : ActionExecutor {
    override suspend fun execute(args: JsonObject): ActionResult = try {
        delegate.execute(args)
    } catch (e: LinkageError) {
        ActionResult.failed("This phone's Android version cannot do that.")
    }
}

/** Applies the root rules to one capability; [fallbacks] holds the ways without root, by tool name. */
class RootRules(private val root: RootAccess, private val fallbacks: Map<String, ActionExecutor> = emptyMap()) {
    fun apply(c: Capability): Capability {
        val executor = if (ToolRootNeeds.of(c.name) == RootNeed.Required) RootRequiredExecutor(c.executor, root)
        else fallbacks[c.name]?.let { RootLadderExecutor(c.executor, it, root) } ?: c.executor
        return c.copy(executor = PlatformGuardExecutor(executor))
    }
}

/**
 * What a model is offered on this phone: every registered tool, minus the root-only ones without root. Without root, the description of a tool
 * that does less says so.
 */
class AdvertisedTools(private val registry: CapabilityRegistry, private val root: RootAccess) {
    /** Waits for the root probe, then lists. */
    suspend fun list(): List<Capability> { root.isRooted(); return listNow() }

    /** Lists from the cached answer; root-only tools stay hidden until the probe has said yes. */
    fun listNow(): List<Capability> {
        val status = root.status.value
        return registry.list().filter { unavailable(it.name) == null }.map { c ->
            val note = ToolRootNeeds.FALLBACK[c.name]
            if (status == RootStatus.NotRooted && note != null) c.copy(description = "${c.description} This phone is not rooted: $note") else c
        }
    }

    /** Why [tool] is not offered here, or null when it is. */
    fun unavailable(tool: String): String? =
        if (ToolRootNeeds.of(tool) == RootNeed.Required && root.status.value != RootStatus.Rooted) RootMessages.NEEDS_ROOT else null
}
