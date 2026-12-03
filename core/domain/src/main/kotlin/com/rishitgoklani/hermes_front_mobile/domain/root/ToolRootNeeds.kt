package com.rishitgoklani.hermes_front_mobile.domain.root

enum class RootNeed {
    /** Works the same with or without root (it may still need an Android permission the user grants). */
    None,
    /** Has a root way and a way without root; without root it does less (see [ToolRootNeeds.FALLBACK]). */
    Fallback,
    /** Only works with root: not offered to any model on a phone without it, and refused if called. */
    Required,
}

/** What every phone tool needs from root. Every tool is listed; a test fails when the phone's tool snapshot has one that is not. */
object ToolRootNeeds {
    val REQUIRED: Set<String> = setOf("shell", "vscreen_open", "vscreen_observe", "vscreen_act", "vscreen_close", "vscreen_status")

    /** Tool -> what is different without root, as one sentence the model is told. */
    val FALLBACK: Map<String, String> = linkedMapOf(
        "system_report" to "memory, storage, uptime and temperature come from public Android readings; the cpu section is not available.",
        "package_info" to "version, enabled state and granted permissions are reported; the standby bucket is not.",
        "device_logs" to "only this app's own log lines are visible; kernel logs are not available.",
        "radio" to "it can read the radios but cannot switch them: it opens the settings page so the user can.",
        "settings_put" to "only the system table can be written, and only after the user allows Modify system settings.",
        "ui_drag" to "the drag is a slow accessibility swipe, which some apps do not treat as press-and-hold.",
        "avatar_import" to "only files the app itself may read can be imported.",
        "avatar_import_clip" to "only files the app itself may read can be imported.",
    )

    val NONE: Set<String> = setOf(
        "time_now", "tts_say", "battery", "app_open", "device_info", "camera_capture", "volume", "brightness", "torch", "ui_tree", "ui_click", "ui_swipe",
        "ui_pinch", "ui_type", "ui_global", "ui_wait_for", "screen_state", "screenshot", "settings_get", "app_list", "app_info", "app_stop", "clipboard_get",
        "clipboard_set", "clipboard_clear", "sensor_list", "sensor_read", "location_get", "network_info", "media_key", "stream_volume", "mic_mute", "vibrate",
        "alarm_set", "overlay_text", "screen_dim", "overlay_clear", "overlay_highlight", "pip_face", "overlay_draw", "face_bubble", "calendar_events",
        "calendar_add_event", "contacts_search", "contacts_add", "sms_read", "sms_send", "call_log", "contacts_delete", "calendar_delete_event", "dnd",
        "app_usage", "file_list", "file_read", "file_write", "file_delete", "file_search", "file_move", "http_request", "timer_start", "timer_list",
        "timer_cancel", "stopwatch", "notifications_list", "notification_dismiss", "notification_act", "notification_post", "notification_history",
        "otp_latest", "face_set", "face_tweak", "persona_list", "persona_set", "persona_save", "persona_delete", "quick_actions", "avatar_mode",
        "avatar_pose", "avatar_animate", "avatar_bones", "avatar_library", "avatar_catalog", "avatar_download", "avatar_clip", "wake_control",
        "presence_check", "kill_switch", "ambient_mode", "audit_log", "routine_add", "routine_list", "routine_remove", "place_add", "place_list",
        "place_remove", "safe_mode", "sound_level", "self_test", "ui_show", "ui_clear", "wake_on_lan", "port_check", "lan_scan", "dns_lookup",
        "mqtt_publish", "download_file", "serve_folder", "archive_zip", "archive_unzip", "file_hash", "quick_note", "notes_search", "health_score",
        "intent_start", "media_search", "audio_record", "audio_route", "sensor_log", "meeting_notes", "macro_record", "macro_play", "macro_list", "macro_delete",
        "lock_display", "visual_watch", "ocr", "table_to_csv", "scan_code", "scan_document", "count_objects", "time_lapse", "video_record",
        "sound_watch", "notifications_rank", "notification_silence", "now_playing", "lock_screen_answer", "charge_limit", "health_check",
        "reminder_when", "routine_template_list", "routine_template_run", "routine_template_cancel", "focus_filter", "quiet_status",
        "alert_escalate", "task", "routine_suggest", "app_state",
    )

    /** Null for a tool nobody classified. */
    fun of(tool: String): RootNeed? = when (tool) {
        in REQUIRED -> RootNeed.Required
        in FALLBACK -> RootNeed.Fallback
        in NONE -> RootNeed.None
        else -> null
    }
}
