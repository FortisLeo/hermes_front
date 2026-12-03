package com.rishitgoklani.hermes_front_mobile.domain.eval

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** How an eval run treats tool calls: [Dry] fakes every side effect; [Ui] also performs real taps, typing and app launches so the screen changes (long tasks). */
enum class EvalProfile {
    Dry, Ui;
    companion object { fun parse(s: String?): EvalProfile = if (s.equals("ui", ignoreCase = true)) Ui else Dry }
}

/**
 * What every phone tool does to the world, so an eval run knows what may really run.
 * Every tool is listed explicitly (a test checks the phone's tool snapshot); an unlisted tool is treated as a side effect.
 * - [READ_ONLY]: only reads (state, files, sensors, the screen); runs for real during evals.
 * - [SIDE_EFFECT]: changes something; faked during evals unless the profile allows it ([UI_REAL]).
 * - [MIXED]: reads or writes depending on the arguments; the predicate says when a call only reads (no level, action=status/list/get...).
 */
object ToolEffects {
    val READ_ONLY: Set<String> = setOf(
        "time_now", "battery", "device_info", "ui_tree", "ui_wait_for", "screen_state", "screenshot", "settings_get", "app_list", "app_info",
        "clipboard_get", "sensor_list", "sensor_read", "location_get", "network_info", "calendar_events", "contacts_search", "sms_read", "call_log",
        "app_usage", "system_report", "package_info", "device_logs", "file_list", "file_read", "file_search", "timer_list", "notifications_list",
        "notification_history", "persona_list", "avatar_bones", "avatar_catalog", "presence_check", "audit_log", "routine_list", "place_list",
        "safe_mode", "sound_level", "self_test", "port_check", "lan_scan", "dns_lookup", "file_hash", "notes_search", "health_score", "media_search",
        "macro_list", "ocr", "table_to_csv", "scan_code", "count_objects", "now_playing", "quiet_status", "routine_template_list", "routine_suggest",
        "app_state", "vscreen_observe", "vscreen_status",
    )

    val SIDE_EFFECT: Set<String> = setOf(
        "tts_say", "app_open", "camera_capture", "torch", "ui_click", "ui_swipe", "ui_pinch", "ui_drag", "ui_type", "ui_global", "settings_put",
        "app_stop", "clipboard_set", "clipboard_clear", "media_key", "vibrate", "alarm_set", "overlay_text", "screen_dim", "overlay_clear",
        "overlay_highlight", "pip_face", "overlay_draw", "calendar_add_event", "contacts_add", "sms_send", "contacts_delete", "calendar_delete_event",
        "file_write", "file_delete", "file_move", "http_request", "timer_start", "timer_cancel", "stopwatch", "notification_dismiss",
        "notification_act", "notification_post", "otp_latest", "face_set", "face_tweak", "persona_set", "persona_save", "persona_delete",
        "quick_actions", "avatar_mode", "avatar_pose", "avatar_animate", "avatar_import", "avatar_download", "avatar_import_clip", "routine_add",
        "routine_remove", "place_add", "place_remove", "ui_show", "ui_clear", "shell", "wake_on_lan", "mqtt_publish", "download_file",
        "archive_zip", "archive_unzip", "quick_note", "intent_start", "audio_record", "macro_record", "macro_play", "macro_delete",
        "scan_document", "video_record", "lock_screen_answer", "routine_template_run", "routine_template_cancel",
        "vscreen_open", "vscreen_act", "vscreen_close",
    )

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.absent(k: String): Boolean = this[k] == null || this[k] is kotlinx.serialization.json.JsonNull
    private fun actionIn(vararg reads: String, absentReads: Boolean = true): (JsonObject) -> Boolean =
        { a -> val v = a.s("action")?.lowercase(); if (v == null) absentReads else v in reads }

    /** Tool -> "this call only reads". */
    val MIXED: Map<String, (JsonObject) -> Boolean> = mapOf(
        "meeting_notes" to actionIn("status", "list", "read", absentReads = false),
        "volume" to { a -> a.absent("level") },
        "brightness" to { a -> a.absent("level") },
        "stream_volume" to { a -> a.absent("level") && a.absent("mute") },
        "mic_mute" to { a -> a.absent("mute") },
        "dnd" to { a -> a.s("mode")?.lowercase().let { it == null || it == "get" } },
        "radio" to { a -> a.s("state")?.lowercase().let { it == null || it == "get" } },
        "face_bubble" to actionIn("status"),
        "wake_control" to actionIn("status"),
        "ambient_mode" to actionIn("status"),
        "lock_display" to actionIn("status"),
        "focus_filter" to actionIn("status"),
        "kill_switch" to actionIn("status"),
        "avatar_library" to actionIn("list"),
        "avatar_clip" to actionIn("list", absentReads = false),
        "serve_folder" to actionIn("status", absentReads = false),
        "sensor_log" to actionIn("status", absentReads = false),
        "visual_watch" to actionIn("status", absentReads = false),
        "time_lapse" to actionIn("status", absentReads = false),
        "sound_watch" to actionIn("status", absentReads = false),
        "audio_route" to actionIn("list"),
        "notification_silence" to actionIn("list", absentReads = false),
        "notifications_rank" to { a -> (a["dismiss_silenced"] as? JsonPrimitive)?.booleanOrNull != true },
        "charge_limit" to actionIn("status", "check"),
        "health_check" to actionIn("status"),
        "reminder_when" to actionIn("list", absentReads = false),
        "alert_escalate" to actionIn("status", absentReads = false),
        "task" to actionIn("status", absentReads = false),
    )

    /** Performed for real in the [EvalProfile.Ui] profile so the screen actually changes; every other side effect stays faked. */
    val UI_REAL: Set<String> = setOf("ui_click", "ui_type", "ui_swipe", "ui_global", "app_open", "intent_start", "ui_wait_for", "ui_tree", "screenshot", "screen_state", "vscreen_open", "vscreen_act", "vscreen_close")

    /** Never dispatched during an eval: multi-finger gestures abort system_server on the Xiaomi test phone. */
    val MULTI_TOUCH: Set<String> = setOf("ui_pinch")

    /** Refused during an eval: verification codes stay with the user. */
    val EVAL_DENIED: Set<String> = setOf("otp_latest")

    /** Every tool this object knows about. */
    val known: Set<String> get() = READ_ONLY + SIDE_EFFECT + MIXED.keys

    /** True when this call only reads (unknown tools are assumed to change something). */
    fun readsOnly(tool: String, args: JsonObject): Boolean = when (tool) {
        in READ_ONLY -> true
        in MIXED -> MIXED.getValue(tool)(args)
        else -> false
    }

    /** True when the call may really run during an eval with [profile]. Read-only shell commands always run, so shell recipes return real output. */
    fun runsReal(tool: String, args: JsonObject, profile: EvalProfile): Boolean =
        readsOnly(tool, args) || (tool == "shell" && ReadOnlyShell.allowed(args.s("cmd"))) ||
            (profile == EvalProfile.Ui && (tool in UI_REAL || (tool == "shell" && UiShell.allowed(args.s("cmd")))))
}

/**
 * Shell commands that only read (dumpsys, settings get, getprop, ls, cat, ...), optionally piped into filters (grep, head, ...).
 * Anything chained, redirected or substituted, and every verb not listed, is treated as a side effect.
 */
object ReadOnlyShell {
    private val forbidden = Regex("""[;&`<>\n]|\$\(""")
    private val anyArgs = setOf(
        "dumpsys", "cat", "ls", "df", "du", "ps", "uptime", "id", "whoami", "uname", "free", "stat", "head", "tail", "grep", "egrep", "wc", "cut",
        "sort", "uniq", "getenforce", "nproc", "which", "echo", "sha256sum", "md5sum", "tr", "awk", "nslookup",
    )
    private val noArgs = setOf("mount", "env", "printenv", "dmesg", "ifconfig")

    fun allowed(cmd: String?): Boolean {
        val c = cmd?.trim().orEmpty()
        if (c.isEmpty() || forbidden.containsMatchIn(c)) return false
        return c.split('|').all { segment(it.trim().split(Regex("\\s+")).filter(String::isNotEmpty)) }
    }

    private fun segment(t: List<String>): Boolean {
        val verb = t.firstOrNull() ?: return false
        val sub = t.getOrNull(1)?.lowercase()
        return when (verb) {
            in anyArgs -> verb != "awk" || t.none { "system" in it }
            in noArgs -> t.size == 1
            "settings" -> sub == "get" || sub == "list"
            "pm" -> sub in setOf("list", "path", "dump")
            "getprop" -> t.size <= 2
            "date" -> t.size == 1 || (t.size == 2 && t[1].startsWith("+"))
            "wm" -> (sub == "size" || sub == "density") && t.size == 2
            "logcat" -> "-d" in t
            "top" -> "-n" in t
            "ping" -> "-c" in t
            "ip" -> sub in setOf("addr", "a", "route", "r", "neigh", "n", "link", "l") && (t.size == 2 || t[2] == "show")
            "cmd" -> t.getOrNull(2)?.lowercase()?.let { s -> listOf("get", "list", "status", "query", "dump").any { s.startsWith(it) } } == true
            "am" -> sub in setOf("get-standby-bucket", "get-current-user", "stack")
            "appops" -> sub == "get"
            else -> false
        }
    }
}

/**
 * Shell commands that only drive the screen (`input tap|swipe|text|keyevent`, `am start`, `monkey -p <pkg>`), which the [EvalProfile.Ui] profile lets
 * through so recipes that tap with the shell still work. One command per call: anything chained or substituted stays faked.
 */
object UiShell {
    private val forbidden = Regex("""[;&|`$<>\n]""")
    private val inputCmd = Regex("""^\s*input\s+(?:touchscreen\s+)?(tap\s+\d+\s+\d+|swipe(\s+\d+){4,5}|text\s+\S.*|keyevent\s+\S+)\s*$""", RegexOption.IGNORE_CASE)
    private val powerKeys = Regex("""keyevent\s+(KEYCODE_)?(POWER|SLEEP|SOFT_SLEEP|26|223|276)\b""", RegexOption.IGNORE_CASE)
    private val launch = Regex("""^\s*(am\s+start(\s+-[aWnd]\s+\S+|\s+-[a-zA-Z]+)*(\s+\S+)?|monkey\s+-p\s+[\w.]+(\s+-c\s+[\w.]+)?\s+1)\s*$""")

    fun allowed(cmd: String?): Boolean {
        val c = cmd?.trim().orEmpty()
        if (c.isEmpty() || forbidden.containsMatchIn(c)) return false
        if (inputCmd.matches(c)) return !powerKeys.containsMatchIn(c)
        return launch.matches(c)
    }
}
