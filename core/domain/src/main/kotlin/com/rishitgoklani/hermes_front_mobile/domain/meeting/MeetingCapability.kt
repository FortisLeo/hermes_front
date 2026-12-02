package com.rishitgoklani.hermes_front_mobile.domain.meeting

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.bridge.Capability
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private const val DESCRIPTION = "Take notes of a meeting: action=start (title) records and transcribes on the phone until stopped; stop writes the summary and action items; status, list, read (id, default latest) and delete (id, ask first). Only start it when the user asks, and tell them to let everyone know it is recording. While it records you cannot hear the user: they say 'stop recording' or tap Stop."

/** `meeting_notes`: the voice and tool door to [MeetingRecorder] and the saved notes. */
fun meetingCapability(recorder: MeetingRecorder, store: MeetingStore) = Capability(
    "meeting_notes", DESCRIPTION,
    """{"type":"object","properties":{"action":{"type":"string","enum":["start","stop","status","list","read","delete"]},"title":{"type":"string"},"id":{"type":"string"},"confirm":{"type":"boolean"}},"required":["action"]}""",
) { a ->
    fun arg(k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    suspend fun pick(): MeetingNote? = store.all().let { all -> if (arg("id").isEmpty()) all.firstOrNull() else all.firstOrNull { it.id == arg("id") || it.title.equals(arg("id"), true) } }
    when (arg("action")) {
        "start" -> if (recorder.start(arg("title"))) ActionResult.completed("Recording starts in a few seconds. Tell the user in one short sentence to let everyone know, and that saying 'stop recording' or tapping Stop ends it.")
        else ActionResult.failed("Meeting notes are already being taken")
        "stop" -> recorder.stop()?.let { ActionResult.completed(listOf(it.summary, it.actions.joinToString("; ")).filter(String::isNotBlank).joinToString(" Actions: ").ifBlank { "Notes saved." }) } ?: ActionResult.failed("No meeting notes to stop")
        "status" -> ActionResult.completed(recorder.status.value?.let { if (it.summarising) "Writing the notes for ${it.title}" else "Recording ${it.title}, ${it.words} words so far" } ?: "Not recording")
        "list" -> ActionResult.completed(store.all().take(15).joinToString("\n") { "${it.id}: ${it.title} (${it.durationMs / 60_000} min, ${it.actions.size} actions)" }.ifEmpty { "No saved meetings" })
        "read" -> pick()?.let { ActionResult.completed(buildString { append(it.title); if (it.summary.isNotBlank()) append("\n").append(it.summary); if (it.actions.isNotEmpty()) append("\nActions: ").append(it.actions.joinToString("; ")); if (it.summary.isBlank()) append("\n").append(it.transcript.take(1_000)) }) } ?: ActionResult.failed("No such meeting")
        "delete" -> if (arg("id").isEmpty()) ActionResult.failed("id required") else if (arg("confirm") != "true") ActionResult(ActionResult.DENIED, "Name the meeting and ask the user, then call again with confirm=true") else if (pick()?.let { store.delete(it.id) } == true) ActionResult.completed("Deleted") else ActionResult.failed("No such meeting")
        else -> ActionResult.failed("action must be start, stop, status, list, read or delete")
    }
}
