package com.rishitgoklani.hermes_front_mobile.domain.appstate

import com.rishitgoklani.hermes_front_mobile.domain.HermesConfig
import com.rishitgoklani.hermes_front_mobile.domain.hermes.HermesPlace
import com.rishitgoklani.hermes_front_mobile.domain.root.RootAccess
import com.rishitgoklani.hermes_front_mobile.domain.root.RootStatus
import com.rishitgoklani.hermes_front_mobile.domain.root.ToolRootNeeds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The phone itself: rooted or not, what that takes away, where Hermes is and whether the remote link is up. */
class PhoneStateProvider(private val root: RootAccess, private val hermes: () -> HermesConfig, private val remoteLink: () -> String = { "off" }) : AppStateProvider {
    override val section = "phone"

    override suspend fun snapshot() = buildJsonObject {
        val rooted = root.isRooted()
        put("rooted", rooted)
        if (!rooted) {
            put("unavailable_tools", buildJsonArray { ToolRootNeeds.REQUIRED.forEach { add(JsonPrimitive(it)) } })
            put("reduced_tools", buildJsonObject { ToolRootNeeds.FALLBACK.forEach { (tool, note) -> put(tool, note) } })
        }
        put("hermes", when (HermesPlace.of(hermes())) { HermesPlace.SamePhone -> "on this phone"; HermesPlace.Remote -> "remote"; HermesPlace.NotSetUp -> "not set up" })
        put("remote_bridge", remoteLink())
    }

    override val changes: Flow<String> = root.status.filter { it != RootStatus.Unknown }.map {
        if (it == RootStatus.Rooted) "This phone is rooted."
        else "This phone is not rooted: there is no shell, and ${ToolRootNeeds.FALLBACK.keys.joinToString()} do less."
    }.distinctUntilChanged()
}
