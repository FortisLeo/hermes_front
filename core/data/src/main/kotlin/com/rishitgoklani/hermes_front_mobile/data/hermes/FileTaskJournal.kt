package com.rishitgoklani.hermes_front_mobile.data.hermes

import com.rishitgoklani.hermes_front_mobile.domain.hermes.OpenTask
import com.rishitgoklani.hermes_front_mobile.domain.hermes.TaskJournal
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/** [TaskJournal] in one small JSON file in the app's private storage; the file is removed when nothing is open. A damaged file reads as empty. */
class FileTaskJournal(private val file: File) : TaskJournal {
    @Synchronized override fun save(open: List<OpenTask>) {
        if (open.isEmpty()) { file.delete(); return }
        val json = buildJsonArray { open.forEach { t -> add(buildJsonObject { put("id", t.id); put("goal", t.goal); put("startedAt", t.startedAt) }) } }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.toString())
        if (!tmp.renameTo(file)) { file.writeText(json.toString()); tmp.delete() }
    }

    @Synchronized override fun load(): List<OpenTask> = runCatching {
        (Json.parseToJsonElement(file.readText()) as JsonArray).mapNotNull { e ->
            val o = e.jsonObject
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            OpenTask(id, (o["goal"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (o["startedAt"] as? JsonPrimitive)?.longOrNull ?: 0L)
        }
    }.getOrDefault(emptyList())
}
