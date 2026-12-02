package com.rishitgoklani.hermes_front_mobile.domain.live

import com.rishitgoklani.hermes_front_mobile.domain.behavior.RunCapability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import com.rishitgoklani.hermes_front_mobile.domain.bridge.CapabilityRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Offline evals for the tool descriptions the voice model reads (they are also what Hermes sees): each one must say when to use the tool,
 * explain the arguments that are not obvious, name the confirmation rule for risky tools, fit the length cap, tell look-alike tools apart,
 * be mentioned in the system prompt, and have eval cases. The descriptions are checked against the snapshot of the phone's tool list, and
 * the snapshot against the Kotlin sources, so neither can drift.
 */
class ToolDescriptionLintTest {
    private val root = File("../..").canonicalFile
    private val tools = Json.parseToJsonElement(javaClass.getResource("/bridge-tools.json")!!.readText()).jsonObject["tools"]!!.jsonArray.map { it.jsonObject }
    private val byName = tools.associateBy { it["name"]!!.jsonPrimitive.content }
    private fun desc(n: String) = byName.getValue(n)["description"]!!.jsonPrimitive.content
    private val registry = CapabilityRegistry(tools.map { t -> Capability(t["name"]!!.jsonPrimitive.content, desc(t["name"]!!.jsonPrimitive.content), t["inputSchema"].toString()) { ActionResult.completed("ok") } })
    private val declared = LiveToolBridge(registry, RunCapability(registry), emptySet()).declarations(all = true)
    private val prompt = LivePrompt.build()

    /** Tools that touch the user's real life or the phone's safety: the description must say to ask first. */
    private val risky = setOf("sms_send", "file_delete", "contacts_delete", "calendar_delete_event", "app_stop", "settings_put", "shell", "kill_switch", "notification_dismiss",
        "macro_play", "archive_unzip", "persona_delete", "routine_remove", "macro_delete", "place_remove", "intent_start", "mqtt_publish", "file_move", "contacts_add")

    /** Look-alike tools: the description of one must name the other, so the model can tell which to pick. */
    private val pairs = listOf("volume" to "stream_volume", "look" to "camera_capture", "timer_start" to "alarm_set", "timer_start" to "reminder_when", "ocr" to "screenshot",
        "face_set" to "face_tweak", "presence_check" to "look", "ui_tree" to "screenshot", "alarm_set" to "reminder_when", "notification_dismiss" to "notification_silence")

    private fun problems(check: (String, JsonObject) -> String?): List<String> = tools.mapNotNull { t -> val n = t["name"]!!.jsonPrimitive.content; check(n, t)?.let { "$n: $it" } }

    @Test fun everyDescriptionFitsTheCapTheBridgeAppliesSoNothingIsCutOff() {
        val over = problems { n, _ -> desc(n).length.takeIf { it > LiveToolBridge.DESCRIPTION_CAP }?.let { "$it chars > ${LiveToolBridge.DESCRIPTION_CAP}" } }
        assertTrue(over.joinToString("\n"), over.isEmpty())
        assertTrue(declared.all { d -> byName[d.name] == null || d.description == desc(d.name) })
    }

    @Test fun everyDescriptionSaysWhenToUseTheTool() {
        val bad = problems { n, _ -> if (desc(n).length < 30 || !desc(n).trim().endsWith(".") ) "too short or not a sentence: '${desc(n)}'" else null }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun nonObviousRequiredArgumentsAreExplained() {
        val bad = problems { n, t ->
            val schema = t["inputSchema"]!!.jsonObject; val props = schema["properties"] as? JsonObject ?: return@problems null
            val req = (schema["required"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
            val unexplained = req.filter { r -> val p = props[r] as? JsonObject; p == null || ("description" !in p && "enum" !in p && !desc(n).contains(r)) }
            unexplained.takeIf { it.isNotEmpty() }?.let { "required ${it.joinToString()} neither described in the schema nor named in the description" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun riskyToolsSayToAskTheUserFirst() {
        val bad = risky.filter { n -> n in byName && !Regex("""\b(ask|confirm)""", RegexOption.IGNORE_CASE).containsMatchIn(desc(n)) }
        assertTrue("these risky tools do not name the confirmation rule: $bad", bad.isEmpty())
    }

    @Test fun lookAlikeToolsPointAtEachOther() {
        val bad = pairs.filter { (a, b) -> a in byName && b in byName && !desc(a).contains(b) && !desc(b).contains(a) }
        assertTrue("no disambiguating sentence between: $bad", bad.isEmpty())
    }

    @Test fun everyToolIsInTheSystemPromptOrDeliberatelyLeftOut() {
        val deliberately = setOf("tts_say")                                   // would speak over the model's own voice
        val missing = byName.keys.filter { it !in deliberately && !Regex("""\b$it\b""").containsMatchIn(prompt) }
        assertTrue("tools the system prompt never mentions: $missing", missing.isEmpty())
    }

    @Test fun everyToolHasAtLeastTwoEvalCases() {
        val ids = File(root, "evals/cases").listFiles { f -> f.extension == "json" && !f.name.startsWith("_") }!!.flatMap { f ->
            Json.parseToJsonElement(f.readText()).jsonArray.map { it.jsonObject["tool"]?.jsonPrimitive?.content } }
        val counts = ids.groupingBy { it }.eachCount()
        val few = (byName.keys + setOf("read_skill", "end_conversation", "look")).filter { it != "tts_say" && (counts[it] ?: 0) < 2 }
        assertTrue("tools with fewer than two eval cases: $few", few.isEmpty())
    }

    @Test fun theSnapshotMatchesTheDescriptionsInTheKotlinSources() {
        val sources = root.listFiles { f -> f.isDirectory && f.name in setOf("core", "app", "feature") }!!.flatMap { d -> d.walkTopDown().filter { it.extension == "kt" && "/main/" in it.path && "/build/" !in it.path }.toList() }.joinToString("\n") { it.readText() }
        fun literal(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\${'$'}").let { it }
        val templated = setOf("app_state", "routine_add", "ui_show")      // their descriptions are filled in at runtime (event list, component names)
        val stale = byName.keys.filter { n -> n !in templated && !sources.contains(literal(desc(n))) && !sources.contains(desc(n).replace("\\", "\\\\").replace("\"", "\\\"")) }
        assertEquals("descriptions in bridge-tools.json that no Kotlin source contains (refresh the snapshot)", emptyList<String>(), stale)
    }
}
