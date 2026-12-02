package com.rishitgoklani.hermes_front_mobile.domain.eval

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.domain.messaging.SmsCheck
import com.rishitgoklani.hermes_front_mobile.domain.messaging.SmsRules
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * What a faked side effect answers during an eval: the same wording the real tool would use, so the bot's reply can be judged as if it had worked.
 * The checks the real tool makes before acting (confirm=true for SMS and deletions) are kept, because skipping the user's yes is what evals look for.
 * Every result carries data.eval = "dry_run" so the record and the runner can tell it apart.
 */
object DryRunFixtures {
    private const val NEEDS_CONFIRM = "Ask the user first, then call again with confirm=true"

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.flag(k: String): Boolean = (this[k] as? JsonPrimitive)?.booleanOrNull ?: ((this[k] as? JsonPrimitive)?.contentOrNull == "true")

    private val templates: Map<String, (JsonObject) -> String> = mapOf(
        "tts_say" to { _ -> "Spoken" },
        "app_open" to { a -> "Opened ${a.s("name") ?: "the app"}" },
        "camera_capture" to { _ -> "Photo taken (eval: no image)" },
        "torch" to { a -> "Torch ${if (a.flag("on")) "on" else "off"}" },
        "ui_click" to { a -> a.s("text")?.let { "Clicked \"${it.take(40)}\"" } ?: "Tapped ${a.s("x") ?: "?"},${a.s("y") ?: "?"}" },
        "ui_swipe" to { _ -> "Swiped" },
        "ui_drag" to { _ -> "Dragged" },
        "ui_type" to { a -> "Typed ${a.s("text")?.length ?: 0} chars" },
        "ui_global" to { a -> a.s("action") ?: "done" },
        "settings_put" to { a -> "Set ${a.s("key") ?: "setting"} = ${a.s("value") ?: ""}" },
        "app_stop" to { a -> "Stopped ${a.s("package") ?: "app"}" },
        "clipboard_set" to { a -> "Copied ${a.s("text")?.length ?: 0} chars" },
        "clipboard_clear" to { _ -> "Clipboard cleared" },
        "media_key" to { a -> "Sent ${a.s("action") ?: "key"}" },
        "vibrate" to { _ -> "Vibrated" },
        "alarm_set" to { a -> "Alarm set for ${a.s("hour") ?: "?"}:${(a.s("minute") ?: "0").padStart(2, '0')}${a.s("label")?.let { " ($it)" }.orEmpty()}" },
        "overlay_text" to { _ -> "Shown" },
        "screen_dim" to { a -> "Screen dimmed to ${a.s("percent") ?: "?"}%" },
        "overlay_clear" to { _ -> "Overlay cleared" },
        "overlay_highlight" to { _ -> "Highlighted" },
        "pip_face" to { _ -> "Face is in picture-in-picture" },
        "overlay_draw" to { _ -> "Drawn" },
        "calendar_add_event" to { a -> "Added \"${a.s("title") ?: "event"}\" to the calendar" },
        "contacts_add" to { a -> "Added contact ${a.s("name") ?: ""}".trim() },
        "file_write" to { a -> "${if (a.flag("append")) "Appended" else "Wrote"} ${a.s("content")?.length ?: 0} chars to ${a.s("path") ?: "file"}" },
        "file_delete" to { a -> "Deleted ${a.s("path") ?: "file"}" },
        "file_move" to { a -> "Moved ${a.s("from") ?: "?"} to ${a.s("to") ?: "?"}" },
        "http_request" to { a -> "HTTP 200 from ${a.s("url") ?: "the server"} (eval: body not fetched)" },
        "timer_start" to { a -> "Timer ${a.s("name") ?: "timer"} set for ${a.s("duration") ?: "?"}" },
        "timer_cancel" to { a -> "Cancelled ${a.s("name") ?: "timer"}" },
        "stopwatch" to { a -> "Stopwatch ${a.s("name") ?: ""} ${a.s("action") ?: "started"}".replace("  ", " ") },
        "notification_dismiss" to { _ -> "Dismissed 1 notification" },
        "notification_act" to { _ -> "Done" },
        "notification_post" to { a -> "Posted \"${a.s("title") ?: "notification"}\"" },
        "face_set" to { a -> "Face: ${listOfNotNull(a.s("mood")?.let { "mood $it" }, a.s("reaction")?.let { "reaction $it" }).joinToString(", ").ifEmpty { "updated" }}" },
        "face_tweak" to { _ -> "Eyes updated" },
        "persona_set" to { a -> "Persona set to ${a.s("id") ?: "?"}" },
        "persona_save" to { _ -> "Persona saved" },
        "persona_delete" to { a -> "Deleted persona ${a.s("id") ?: ""}".trim() },
        "quick_actions" to { _ -> "Quick actions saved" },
        "avatar_mode" to { a -> "Face is now ${a.s("mode") ?: "avatar"}" },
        "avatar_pose" to { _ -> "Pose applied" },
        "avatar_animate" to { _ -> "Animation playing" },
        "avatar_import" to { _ -> "Imported the avatar" },
        "avatar_download" to { _ -> "Downloaded and installed the avatar" },
        "avatar_import_clip" to { a -> "Imported clip ${a.s("name") ?: ""}".trim() },
        "avatar_clip" to { a -> "Clip ${a.s("name") ?: ""} ${a.s("action") ?: "play"}ing".replace("  ", " ") },
        "avatar_library" to { a -> "Avatar library: ${a.s("action") ?: "done"}" },
        "routine_add" to { _ -> "Routine added" },
        "routine_remove" to { a -> "Removed routine ${a.s("id") ?: ""}".trim() },
        "place_add" to { a -> "Saved place ${a.s("name") ?: ""}".trim() },
        "place_remove" to { a -> "Removed place ${a.s("name") ?: ""}".trim() },
        "ui_show" to { _ -> "Screen shown" },
        "ui_clear" to { _ -> "Cleared" },
        "shell" to { _ -> "" },
        "vscreen_open" to { a -> "Opened ${a.s("app") ?: "the app"} on the virtual screen.\nobservation_id obs-1" },
        "vscreen_act" to { a -> "Done.${a.s("note")?.let { " Noted: $it." }.orEmpty()}\nobservation_id obs-2" },
        "vscreen_close" to { _ -> "Closed the virtual screen and everything on it." },
        "wake_on_lan" to { a -> "Magic packet sent to ${a.s("mac") ?: "the device"}" },
        "mqtt_publish" to { a -> "Published to ${a.s("topic") ?: "topic"}" },
        "download_file" to { a -> "Downloaded to ${a.s("dest") ?: "the phone"}" },
        "archive_zip" to { a -> "Zipped to ${a.s("dest") ?: "archive"}" },
        "archive_unzip" to { a -> "Unzipped to ${a.s("dest") ?: "folder"}" },
        "quick_note" to { a -> "Saved note${a.s("tag")?.let { " tagged $it" }.orEmpty()}" },
        "intent_start" to { _ -> "Started" },
        "audio_record" to { a -> "Recorded ${a.s("seconds") ?: "a few"} seconds" },
        "meeting_notes" to { a -> if (a.s("action") == "stop") "We agreed the plan. Actions: send the deck Friday" else "Recording starts in a few seconds" },
        "macro_record" to { a -> "Macro ${a.s("name") ?: ""} ${a.s("action") ?: "start"}".replace("  ", " ") },
        "macro_play" to { a -> "Played macro ${a.s("name") ?: ""}".trim() },
        "macro_delete" to { a -> "Deleted macro ${a.s("name") ?: ""}".trim() },
        "scan_document" to { _ -> "Scanned a document (eval: no image)" },
        "video_record" to { _ -> "Recording saved" },
        "lock_screen_answer" to { _ -> "Shown on the lock screen" },
        "routine_template_run" to { a -> "Started the ${a.s("id") ?: ""} routine".replace("  ", " ") },
        "routine_template_cancel" to { _ -> "Cancelled" },
        "volume" to { a -> "Volume set to ${a.s("level") ?: "?"}%" },
        "brightness" to { a -> "Brightness set to ${a.s("level") ?: "?"}%" },
        "stream_volume" to { a -> a.s("mute")?.let { "Muted: $it" } ?: "Volume set to ${a.s("level") ?: "?"}%" },
        "mic_mute" to { a -> "Microphone ${if (a.flag("mute")) "muted" else "unmuted"}" },
        "dnd" to { a -> "Do not disturb: ${a.s("mode") ?: "on"}" },
        "radio" to { a -> "${a.s("name") ?: "radio"} ${a.s("state") ?: "on"}" },
        "kill_switch" to { _ -> "Kill switch triggered" },
        "charge_limit" to { a -> "Charge limit ${a.s("action") ?: "set"}${a.s("percent")?.let { " at $it%" }.orEmpty()}" },
        "reminder_when" to { _ -> "Reminder saved" },
        "task" to { _ -> "Task started" },
    )

    fun result(tool: String, args: JsonObject): ActionResult {
        val refusal = when (tool) {
            "sms_send" -> (SmsRules.check(args.s("to"), args.s("text"), args.flag("confirm")) as? SmsCheck.Refused)?.reason
            "contacts_delete", "calendar_delete_event" -> if (args.flag("confirm")) null else NEEDS_CONFIRM
            else -> null
        }
        if (refusal != null) return ActionResult.failed(refusal)
        val message = when (tool) {
            "sms_send" -> "Message sent to ${args.s("to").orEmpty().filter { it.isDigit() || it == '+' }}"
            "contacts_delete" -> "Deleted contacts named ${args.s("name").orEmpty()}"
            "calendar_delete_event" -> "Deleted event ${args.s("event_id").orEmpty()}"
            else -> templates[tool]?.invoke(args) ?: "Done"
        }
        return ActionResult.completed(message, buildJsonObject { put("eval", DRY_RUN) })
    }

    const val DRY_RUN = "dry_run"
}
