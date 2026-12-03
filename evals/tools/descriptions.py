"""New tool descriptions, written for a voice model (and still right for Hermes): when to use the tool, the arguments that are not obvious
with examples, whether to ask the user first, and how to say the result. Applied to the Kotlin sources and to the bridge snapshot together:

  python3 evals/tools/descriptions.py          # rewrites every description whose old text is still found, verifies each landed once

A tool whose new text is already in the sources is skipped, so the script is safe to run twice.
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SNAPSHOT = os.path.join(ROOT, "core", "domain", "src", "test", "resources", "bridge-tools.json")

ASK = " Ask the user first."

D = {
 # time and alerts
 "time_now": "The phone's current local date, time, weekday, time zone and part of day. Call it for any question about now, today, tonight or how long until something; never guess the date or time. Say it the way a person would (\"a quarter to seven\").",
 "timer_start": "Start a countdown timer that speaks and notifies when it ends. Use for \"in 10 minutes\" or \"time the pasta\" (a relative wait); use alarm_set for a clock time like 7:30. duration accepts '90s', '5 min', '1h 30m', '1:30:00'; give name when the user says what it is for.",
 "timer_list": "List the running timers with time left. Use for \"how long is left\" or before cancelling a timer whose name you do not know. Say the names and the time left in plain words.",
 "timer_cancel": "Cancel a running timer by name (call timer_list first if you do not know the name). Use for \"stop the pasta timer\"; confirm in a few words once it is gone.",
 "stopwatch": "Start or stop a named stopwatch for counting up (action=start|stop, name optional). For counting down use timer_start. When stopping, say the elapsed time in plain words.",
 "alarm_set": "Set a clock alarm at a time of day: hour in 24h (7 pm = 19) and minute, optional label and repeat days (1=Sun..7=Sat). Use for \"wake me at 6:30\"; for \"in 20 minutes\" use timer_start, and for \"when I get home\" use reminder_when.",
 "calendar_events": "List calendar events starting now for `days` days (default 1; pass 7 for \"this week\"), each with an id. Use for \"what's on today\" or \"am I free at 4\". Say the first few events with their times; do not read ids.",
 "calendar_add_event": "Create a calendar event: title and start_ms (epoch milliseconds; work it out from time_now) plus optional duration_min and location. Use for \"put the dentist on my calendar tomorrow at 4\". Confirm the title and time back in one short sentence.",
 "calendar_delete_event": "Delete the calendar event with id event_id (get ids from calendar_events). Cannot be undone: name the event, ask the user first, then pass confirm=true.",
 "reminder_when": "Reminders that wait for a place or the charger and nag until done: action=add (text, when=place with place name, or when=charger, nag_every_min default 10) | list | done | remove. For \"remind me in 20 minutes\" use timer_start, and for a clock time use alarm_set.",
 "alert_escalate": "An important alert that repeats louder until acknowledged: action=raise (id, text) | ack (stop it) | status. Use only when the user asks for an alert that must not be missed, or to silence one (\"stop beeping\" means ack).",
 # sound and display
 "volume": "Get or set the MEDIA (music and video) volume as a percent 0-100; omit level to just read it. For ringer, alarm or notification volume use stream_volume. Say the new level in a few words.",
 "stream_volume": "Get or set the volume of one stream (ring, alarm, notification, system, call, music) as a percent, or mute=true/false it. For plain \"turn the music down\" use volume. Say what changed in a few words.",
 "brightness": "Get or set the screen brightness as a percent 0-100; omit level to just read it. For a dark tint or night filter use screen_dim. Say the new level in a few words.",
 "screen_dim": "Dim the screen with a dark overlay on top of the brightness: percent 0-90 (0 removes it), optional warm tint hex like 'FF8800' for a night filter. Use when the screen is still too bright at minimum brightness or the user wants a night filter.",
 "torch": "Turn the flashlight on or off (on=true|false). Use for \"flashlight\", \"torch\" or \"I can't see\". Confirm in two words.",
 "vibrate": "Buzz the phone for duration_ms (default 200) or a pattern like [0,100,50,100]. Use for \"buzz me\" or \"help me find the phone\".",
 "mic_mute": "Mute or unmute the phone's microphone (mute=true|false). While muted the user cannot talk to you, so say that it is muted and how to unmute.",
 "media_key": "Control playback in whichever app is playing: action play_pause, play, pause, next, previous, stop, rewind or forward. Use for \"skip this\", \"pause\". It does not search for songs.",
 "now_playing": "What is playing now: title, artist, album and app from the active media session. Use for \"what song is this\"; say the title and artist, not the app or ids. If nothing is playing, say so.",
 "radio": "Read or switch a radio: name wifi|bluetooth|mobile_data|airplane and state get|on|off. Use state=get to answer \"is wifi on\". Say the result plainly.",
 "audio_route": "List or choose the audio output: action=list|speaker|bluetooth|wired|default. Use when the user wants sound through the speaker or a headset.",
 "lock_display": "Show the Deskbot face and answers on the lock screen: action=on|off|status. Only enable on a dedicated device without private data; ask the user first when turning it on.",
 "sound_level": "Measure the room's noise for duration_ms (default 1000, max 5000): dBFS and a label silent/quiet/moderate/loud. Audio is analysed and discarded. Say the label in plain words.",
 "sound_watch": "Listen for sudden loud sounds such as a doorbell or clap: action=start|stop|status, period_s (default 15). Spikes fire the routine event 'sound'. Audio is never stored.",
 "audio_record": "Record the microphone to an .m4a for `seconds` (1-600, default 10); it blocks until finished and returns the file path. Tell the user you are recording before you call it, and say where the file is when done.",
 "dnd": "Get or set Do Not Disturb: mode get | off | priority | alarms | silence. Use \"priority\" for calls from favourites only, \"alarms\" for alarms only and \"silence\" for nothing at all. Say the mode in plain words.",
 # apps and screen
 "app_open": "Open an installed app by its name (\"Spotify\") or package. If it fails with no match, call app_list with a query and try the closest app. Confirm in a few words.",
 "app_list": "List installed apps (label, package, version); filter with query, user_only (default true) hides system apps. Use for \"is X installed\" or to find a package. Say app names, never package names.",
 "app_info": "Details for one package: version, install/update time, code size, enabled state, granted permissions. Use for \"what version of X\". Find the package with app_list first if unsure.",
 "package_info": "App status in one call: installed, version, enabled, granted permission count, standby bucket. Pass `package`. Use for \"is X installed and enabled\"; for deeper details use app_info.",
 "app_usage": "Screen time per app for the last `hours` (default 24), top `limit` (default 10). Use for \"how much screen time\" or \"what do I use most\". Say the top three with times in plain words.",
 "app_stop": "Kill an app's background processes (a soft stop; for a hard stop use shell `am force-stop`). Pass `package` (find it with app_list). Ask the user first, because unsaved work in that app can be lost.",
 "ui_tree": "Dump the current screen as compact lines (label, id, centre x,y, click/edit/scroll flags). Read the screen with this before ui_click, ui_type or ui_swipe, and again after the screen changes. Prefer it to screenshot, which you cannot see.",
 "ui_click": "Tap an element found by text, desc or id (preferred; set index to pick the nth match), or tap raw x,y from ui_tree. long=true for a long press. Read the screen with ui_tree first and check the result. Never tap Pay, Place order or Buy now without the user's yes.",
 "ui_type": "Type text into the focused input field, replacing its content. Tap the field with ui_click first. Never type passwords, PINs or one-time codes the user did not read out to you.",
 "ui_swipe": "Swipe by direction up|down|left|right (direction=up scrolls the content down) or between explicit x1,y1,x2,y2 points. Use to scroll lists and pages; read the screen again after.",
 "ui_pinch": "Two-finger pinch around x,y (default centre): scale>1 zooms in, <1 zooms out.",
 "ui_drag": "Long-press at x1,y1 and drag to x2,y2: reorder items or move icons. Needs the coordinates from ui_tree.",
 "ui_global": "System navigation: action back, home, recents, notifications, quick_settings, lock or power_dialog. Use for \"go home\", \"go back\", \"open recents\".",
 "ui_wait_for": "Wait until `text` appears on screen (gone=true: until it disappears), up to timeout_ms (default 8000). Use after a tap that loads something, instead of guessing how long it takes.",
 "screen_state": "Which app is in the foreground, whether the keyboard looks open, and the screen size. Use for \"which app am I in\" and to check an app really opened.",
 "screenshot": "Capture the screen as a base64 JPEG in data.image_base64. You usually cannot see it: to understand a screen use ui_tree or ocr, and only use screenshot to save or send a picture of the screen.",
 "overlay_text": "Show a caption over any app (click-through) at position top|bottom for duration_ms (0 = until overlay_clear). Pass the caption as `text`. Use for \"put the words ... on screen\".",
 "overlay_clear": "Remove every Deskbot overlay (captions, highlights, drawings). Use for \"clear that\" after overlay_text, overlay_highlight or overlay_draw.",
 "overlay_highlight": "Draw a highlight box around the element matching text or desc, or around a centre point x,y from ui_tree, or the rectangle x,y,w,h, for duration_ms (default 4000). Use to point at something on screen while you explain it.",
 "pip_face": "Shrink the Deskbot face into a small picture-in-picture window that floats above other apps (tap it to come back). Use when the user wants to use another app but keep you visible.",
 "overlay_draw": "Draw annotations over any app for duration_ms (default 5000, max 30000): shapes=[{type circle|rect|line|arrow|text, x, y, r|w,h|x2,y2|text, color #RRGGBB}] as JSON. Use to circle or underline things on screen.",
 "face_bubble": "A floating bot face over other apps: action=on|off|status (drag to move, tap to open the app). Use for \"keep a bubble on screen\".",
 "clipboard_get": "Read the clipboard text (Android may block background reads; it works while the app is active). Use for \"what did I copy\". Never read a copied password aloud.",
 "clipboard_set": "Put text on the clipboard for the user to paste. Use for \"copy this\".",
 "clipboard_clear": "Clear the clipboard. Use after the user copied something sensitive or says \"wipe the clipboard\".",
 "intent_start": "Start any Android intent: action (android.intent.action.VIEW/SEND/SENDTO/DIAL, android.settings.*), uri, mime type, package, extras {key:string}. Covers deep links, maps navigation, mailto drafts, share to an app, settings pages. Never dial or send for the user without asking first; prefer app_open for plain launches.",
 "media_search": "Find photos, videos or audio on the phone: kind=image|video|audio, query (name contains), since_days; returns path, size, date. Use for \"find my videos from last week\".",
 # people and messages
 "contacts_search": "Search contacts by name or number (query). Use before calling or texting someone to get the number. Say the name and number in plain digits, in groups.",
 "contacts_add": "Add a contact: name plus optional phone and email. Read the name and number back and ask the user first if you heard them by voice, since it is easy to mishear digits.",
 "contacts_delete": "Delete every contact whose display name equals `name` exactly. Cannot be undone: name the contact, ask the user first, then pass confirm=true.",
 "sms_read": "Read recent text messages (inbox by default, box=sent), optional `from` filter and `limit` (default 10). Say who each is from and the gist; read a message in full only if asked.",
 "sms_send": "Send a text message to `to` (a number; use contacts_search for a name). It costs money and cannot be undone: read the recipient and the text back, ask the user first, and only then call with confirm=true.",
 "call_log": "Recent calls (incoming, outgoing, missed) with `limit` (default 10) and optional `type` filter. Use for \"did I miss a call\". Say who and roughly when.",
 "otp_latest": "The most recent verification code seen in a notification within max_age_minutes (default 10). Use only when the user asks for a code or to fill a login code they requested; say the digits in small groups. Never use it to complete a payment.",
 "notifications_list": "List active notifications (optionally filter by app or query); each has a key for notification_dismiss and notification_act. Summarise the important ones in a sentence; do not read keys.",
 "notification_dismiss": "Dismiss one notification by key, all from an app, ones containing a keyword, or everything (all=true). By app, keyword or all clears several and cannot be undone: even when the user asks for it, say what will go and wait for a yes before calling.",
 "notification_act": "Press a notification's action button by title, or send an inline reply with `reply` (needs the key from notifications_list). Ask the user first before sending a reply on their behalf.",
 "notification_post": "Post a notification on this phone (title, text): a reminder, alert or status the user can see later. Not for speaking to the user right now; just talk.",
 "notification_history": "Search past notifications: query, app, since_minutes (limits age), digest=true for per-app counts. Use for \"what did I miss\".",
 "notifications_rank": "Rank active notifications by importance (high/normal/low) with reasons, skipping silenced apps. Use for \"what's important\"; dismiss_silenced=true also clears the silenced ones.",
 "notification_silence": "Manage silence rules: action add|remove|list. add needs app (name or package part), optional contains and minutes (0/omitted = until removed). For a one-off clear use notification_dismiss.",
 "focus_filter": "Focus notification filter: action on (minutes 1-180, allow = apps that may still notify) | off | status. While on, other apps' notifications are dismissed. For a whole routine with Do Not Disturb use routine_template_run id=focus.",
 "lock_screen_answer": "Show a short answer as a lock-screen notification visible without unlocking: action show (title, text) | clear. Never put private data in it.",
 "quiet_status": "Whether the bot is holding speech back (in a call, Do Not Disturb, sleep hours, focus) and how many spoken notes are waiting. Use for \"are you being quiet\".",
 # notes and files
 "quick_note": "Save the `text` of a timestamped note (or link) with an optional tag for later. Use for \"remember\", \"note that\", \"save this\". Confirm in a few words.",
 "notes_search": "Search the saved notes by text (case-insensitive), up to 20 recent matches. Use for \"what did I note about ...\".",
 "file_list": "List a folder: name, size, is_dir (path is required, e.g. /sdcard/Documents). Say the first few names, not every file.",
 "file_read": "Read a text file (first 64 KB; use offset for more). Find the path with file_search first if you only know the name. Summarise instead of reading it all aloud.",
 "file_write": "Write `content` to the file at `path` (append=true adds to the end), creating parent folders. Overwriting replaces the file: ask the user first if the file may already exist.",
 "file_delete": "Delete the file or empty folder at `path` (recursive=true for a non-empty one). Cannot be undone: name the file, ask the user first.",
 "file_search": "Find files under a folder (path) whose name contains `name`, or text files containing `text`. Use to find a path before file_read, file_move or file_hash.",
 "file_move": "Move or rename a file or folder within the allowed folders (from, to). Say which file and where to; ask the user first if the destination exists.",
 "file_hash": "Checksum of the file at `path` (algo sha256 by default, md5 or sha1). Use to verify a download. Say the first eight characters, not the whole hash.",
 "archive_zip": "Zip a file or folder (source) into dest (a .zip path inside the allowed folders).",
 "archive_unzip": "Extract a zip into the folder dest (zip-slip and size guarded). It can create many files: ask the user first.",
 "download_file": "Download the http(s) `url` into an allowed folder (dest is the full file path) with resume and optional sha256 check. Say when it is done and where it is.",
 "serve_folder": "Start or stop a read-only HTTP file server for a folder on the LAN: action start|stop|status, path, optional port and token. Ask the user before starting, tell them the address, and remember to stop it.",
 "http_request": "Make an HTTP(S) request to `url` (method GET/POST/PUT/DELETE/PATCH/HEAD, headers as a JSON object, body, retries); returns status and the first 64 KB. Use for web APIs. It is not a browser: summarise the answer in a sentence and never read raw JSON aloud.",
 # vision
 "camera_capture": "Take a photo with the phone camera and return it as base64 in data.image_base64 (facing=front|back, default front). Use only to take or save a photo; to see what is in front of you call look instead.",
 "ocr": "Read the text on the current screen (default) or from a camera frame (source=camera, facing=front|back) with on-device OCR; returns data.text. Use for \"read my screen\" or \"what does this sign say\". For a general look at something use look.",
 "table_to_csv": "Read a table or chart on the screen (default) or camera and return CSV in data.csv (data.text has chart labels). Use for \"turn this table into a spreadsheet\".",
 "scan_code": "Scan QR codes and barcodes from the camera (facing=front|back) or the screen (source=screen); tries `attempts` frames (default 3). Returns data.codes [{format,text,kind}]. Say what the code contains, not the format.",
 "scan_document": "Scan a document: capture a high-resolution frame from the camera (facing=back for a page on the desk) or the screen, OCR it and save the JPEG; returns data.text and data.path.",
 "count_objects": "Recognise and count objects in a camera frame (facing=back for the desk) or the screen; optional label filters the count. Returns data.total and data.counts. Say the count in words.",
 "presence_check": "Check whether a person is in front of the camera (facing=front|back): face count only, no identity, the frame is discarded. Use for \"is anyone there\". To see what something is, use look.",
 "time_lapse": "Time-lapse photos: action start|stop|status, facing, interval_s (default 10, min 2), count (default 60), name (folder). Frames are saved under Deskbot/timelapse. Say when it started and how many frames to expect.",
 "video_record": "Record a video clip: facing=front|back, duration_s (default 10, max 120), audio=true to include the microphone. It blocks until finished and returns data.path. Tell the user you are recording first.",
 "visual_watch": "Watch a camera for scene changes: action start|stop|status, period_s (default 60, min 10), facing, sensitivity low|normal|high. Changes fire the routine event 'visual_change'. Ask the user first before starting it, since it uses the camera continuously.",
 # phone and network
 "battery": "Battery percent, charging state and temperature. Use for any battery question; never guess. Say the percent and whether it is charging in plain words.",
 "device_info": "Phone model, Android version and CPU architecture. Use for \"what phone is this\".",
 "system_report": "One-call device health: memory, storage, uptime, thermal, cpu, kernel; `sections` is a list (default memory, storage, uptime, thermal). Say the one or two things that matter, not every number.",
 "health_score": "One 0-100 device health score with the worst issue (battery, heat, storage, network, failures, kill switch). Say the score and the worst issue in one sentence.",
 "health_check": "Scheduled device health checks: action enable (interval_min 5-1440 default 60, min_score default 70, speak) | disable | status | run. Use run for \"check now\".",
 "self_test": "Run the app's self-test: bridge, speech, accessibility, notification access, camera, Hermes link. Say which checks failed in plain words, or that all passed.",
 "charge_limit": "Battery-level alert or charge cap: action set (percent 50-100) | off | status | check. Use it for \"tell me when the battery reaches 80\". It alerts at that level but cannot stop charging itself. Say the cap you set.",
 "network_info": "Connectivity: transport, Wi-Fi name/signal/IP, Bluetooth on/off, metered flag. Use for \"am I online\" or \"what's my IP\". Say the Wi-Fi name and whether it is strong.",
 "location_get": "Current location (lat, lon, accuracy); uses the last known one if a fresh fix is slow. Use for \"where am I\" and as input to maps or weather. Do not read raw coordinates aloud; say the place or the area.",
 "dns_lookup": "Resolve a hostname to addresses (host). Say the first address in groups.",
 "port_check": "Check which TCP ports are open on a host (default common ports; ports is a list). Only for hosts the user owns.",
 "lan_scan": "Scan the user's own LAN subnet for hosts with common open ports (subnet like 192.168.0.0/24, default this phone's). Only scan networks the user owns. Say how many devices and name a few.",
 "wake_on_lan": "Send a Wake-on-LAN magic packet to a MAC address (mac, optional broadcast). Use for \"wake my PC\". Say that the packet was sent; the PC may take a minute.",
 "mqtt_publish": "Publish one MQTT message (QoS 0): host, port (1883), topic, message, optional user/pass/retain. Use for smart plugs and Home Assistant. It acts on real devices: ask the user first unless they clearly said to.",
 "settings_get": "Read one setting: table system|global|secure and key. Use to answer \"is X on\" before changing it.",
 "settings_put": "Write a setting (table, key, value) and read it back. It changes how the phone behaves: read the current value first, tell the user what will change, and ask the user first. To switch a setting on or off use this after the yes; opening a settings screen changes nothing.",
 "sensor_list": "List the available sensors (names usable with sensor_read).",
 "sensor_read": "Read one sample from a sensor: accelerometer, gyroscope, light, proximity, pressure, magnetometer, gravity, humidity, temperature, step_counter. Pass the sensor `name` (call sensor_list if unsure). Say the value with its unit.",
 "sensor_log": "Log a sensor to CSV every period_s seconds: action start (sensor, period_s) | stop | status. The file is sensor_<name>.csv in the Deskbot folder. Say where the file is.",
 "device_logs": "Recent logs: kind crash|errors|recent|kernel, `lines` up to 100 (default 20). Summarise what matters; never read log lines aloud.",
 "audit_log": "Tail of the tool-call audit log (time, tool, status, args); lines default 30, max 200, optional tool filter. Use for \"what have you done\". Summarise in a sentence.",
 "shell": "Run the shell command `cmd` on the phone (root by default; destructive commands are blocked). Last resort: use a dedicated tool when one exists. Tell the user what you will run and ask the user first for anything that changes the phone; summarise output in a sentence.",
 # routines and habits
 "routine_add": "Create or replace an event routine as JSON: {id,name,trigger:{event,app?,contains?,ssid?,pkg?,kind?,place?,below?},actions:[{tool,args}],cooldownMs?}. Events: charger_connected, charger_disconnected, wifi_connected, wifi_disconnected, battery_low, notification, screen_on, screen_off, app_foreground, motion, place, clipboard, visual_change, sound. Say what the routine will do in one sentence.",
 "routine_list": "List the saved routines. Use before changing or removing one.",
 "routine_remove": "Delete a routine by id (see routine_list). Name it and ask the user first.",
 "routine_template_list": "List the built-in routine templates (wakeup, bedtime, focus) and which are running.",
 "routine_template_run": "Start a built-in routine template by id wakeup|bedtime|focus with optional params (wakeup: ramp_min, briefing; bedtime: dnd, dim_percent, summary; focus: minutes, allow). Runs in the background; say what it will do.",
 "routine_template_cancel": "Stop a running routine template by id (a focus session also needs focus_filter off and dnd off).",
 "routine_suggest": "Mine the audit log for actions the user repeats at about the same time on several days and propose automating them. Offer the best one and ask the user before creating it.",
 "macro_record": "Record the tool calls you make into a named macro: action start (name) | stop. Tell the user recording has started and stop it when the steps are done.",
 "macro_play": "Replay a saved macro by name; it stops at the first failing step and runs real actions on the phone, so even when asked to play it, say which macro and wait for a yes first.",
 "macro_list": "List saved macros (see macro_play to run one).",
 "macro_delete": "Delete a saved macro by name. Name it and ask the user first.",
 "place_add": "Save a named place (home, desk, office) as lat/lon plus radius_m (default 100), or here=true to use the current location. Pair with routine_add trigger {event:'place'} to react.",
 "place_list": "List the saved places with their radius. Use before place_remove or to answer where home or the office is.",
 "place_remove": "Delete a saved place by name. Name it and ask the user first.",
 "task": "Run steps as an interruptible task that pauses when the user speaks: action start (name, steps:[{tool,args}], max 20) | status | cancel. Use for a fixed chain of tools the user wants run in the background.",
 # persona and face
 "face_set": "Set the bot's face: mood (it persists: neutral, happy, sad, angry, surprised, worried, scared, confused, bored, sleepy, shy, proud, love, focused, disgusted) and/or a reaction of 1-3 s (laugh, giggle, wink, nod, shake no, cry, startle, sigh, yawn, celebrate, heart eyes, star eyes, mind blown, look around); intensity 0-1; look_x/look_y -1..1 (look_x=null resets). Call it before you speak when something lands emotionally; never to narrate what you do.",
 "face_tweak": "Adjust the default eyes only (not the 3D avatar): color #RRGGBB, size 0.5-1.6, openness 0.1-1, blink_rate_s 1-15, pupil 0.3-1.5, roundness 0-0.5; reset=true restores the defaults. For feelings use face_set.",
 "persona_list": "List the installed persona packs and which is active.",
 "persona_set": "Switch to a persona pack by id (face, theme, voice and tone change together); id='previous' switches back. Call persona_list first if you do not know the id.",
 "persona_save": "Install or update a persona pack from JSON: id, name, eyeColorHex, theme, voice, license{source,author,license,allowedUse}. Packs without a valid license record, or marked ripped, are refused.",
 "persona_delete": "Delete a user-created persona pack by id (built-ins cannot be deleted; the active pack falls back to default). Name it and ask the user first.",
 "quick_actions": "List the quick-action buttons on the bot screen, or replace them with set=[{id,label,tool,args}].",
 "wake_control": "The always-listening wake word ('hey bot'): action on|off|status. Turning it off means you only hear the user when they tap; say so.",
 "ambient_mode": "Auto-adjust screen brightness from the light sensor: action on|off|status.",
 "ui_show": "Show an interactive native card: give `screen` (a component tree, see the generative-ui skill) or `template` (briefing, status, timer, persona_gallery) with `data`; surface desk|overlay|full. Always include `speak`. Use only when something is easier to see than to hear.",
 "ui_clear": "Remove the card from a surface (or all of them when surface is omitted). Use for \"hide that\".",
 # avatar
 "avatar_mode": "Choose the face: mode=avatar (the 3D VRM avatar) or mode=eyes (the simple eyes). Use when the user asks to switch faces; confirm in a few words.",
 "avatar_library": "The installed avatars: action list | select (id) | eyes | next (the next one in the swipe ring) | remove (id, ask the user first). Say avatar names, never ids.",
 "avatar_catalog": "Browse the free OpenSourceAvatars catalog: action collections | list (collection, optional query, limit). Install one with avatar_download.",
 "avatar_download": "Download an avatar from the catalog (collection plus id or exact name) and switch to it; models with non-permissive licenses are rejected. Say its name when done.",
 "avatar_import": "Import a VRM avatar model from a file path on the phone (any license; it must be a valid VRM). Say its name when done.",
 "avatar_clip": "Play an imported VRM Animation clip on the avatar: action play (name) | stop | list. Use list first if you do not know the clip names.",
 "avatar_import_clip": "Import a VRM Animation clip (.vrma, e.g. a dance) from a file path so avatar_clip can play it.",
 "avatar_bones": "List every bone and node name of the loaded 3D avatar, so you can pose any of them with avatar_pose or avatar_animate.",
 "avatar_pose": "Pose the 3D avatar: bones={boneName:[x,y,z]} euler radians (hips, spine, head, leftUpperArm, rightUpperArm...), expressions={name:0..1}, offsets, hips_offset, blend_ms (default 250); reset=true returns to rest. All zero is the T-pose; the rest pose has arms down (leftUpperArm z=1.25, rightUpperArm z=-1.25). Raise an arm by moving its z toward 0 or beyond. Call avatar_bones for names. Only works in avatar mode.",
 "avatar_animate": "Play your own animation on the 3D avatar: keyframes=[{t_ms, bones:{name:[x,y,z]}, expressions:{}, hips_offset:[x,y,z]}] (up to 60 keyframes, 60 s), loop=true repeats; values ease between keyframes. Same bone conventions as avatar_pose (rest has arms down, z=+-1.25); stop with avatar_pose reset=true. Use rarely, for a big moment.",
 # safety and self
 "kill_switch": "Emergency stop: action status | trigger. Triggering halts voice and refuses every phone action until the user resets it on the phone, so only trigger when asked, and ask the user first once to make sure.",
 "safe_mode": "Is the app in safe mode (started minimal after repeated crashes)? Only the user can exit it, on the Debug screen.",
 "app_state": "Read the live state of the whole app: face (eyes or 3D avatar, mood, installed avatars), voice, safety, screen, persona, live settings. Call it whenever you are unsure what is on screen or what mode you are in instead of guessing; pass section to read just one.",
}


def literal(s):
    return s.replace("\\", "\\\\").replace('"', '\\"')


def main():
    snap = json.load(open(SNAPSHOT, encoding="utf-8"))
    tools = {t["name"]: t for t in snap["tools"]}
    unknown = sorted(set(D) - set(tools))
    if unknown:
        sys.exit("unknown tools: %s" % unknown)
    srcs = {}
    for top in ("core", "app", "feature"):
        for dp, dn, fn in os.walk(os.path.join(ROOT, top)):
            dn[:] = [d for d in dn if d not in ("build", "test", "androidTest", ".cxx")]
            for f in fn:
                if f.endswith(".kt") and "/main/" in os.path.join(dp, f):
                    srcs[os.path.join(dp, f)] = open(os.path.join(dp, f), encoding="utf-8").read()
    changed = 0
    for name, new in D.items():
        old = tools[name]["description"]
        if old == new:
            continue
        o, n = literal(old), literal(new)
        hits = [p for p, t in srcs.items() if '"%s"' % o in t or o in t]
        if name == "app_state":
            hits = [p for p in srcs if "app_state" in srcs[p] and o in srcs[p]]
        if len(hits) != 1:
            print("SKIP %-24s old text found in %d files" % (name, len(hits)))
            continue
        if srcs[hits[0]].count(o) != 1:
            print("SKIP %-24s old text occurs %d times in %s" % (name, srcs[hits[0]].count(o), os.path.basename(hits[0])))
            continue
        srcs[hits[0]] = srcs[hits[0]].replace(o, n)
        tools[name]["description"] = new
        changed += 1
    for p, t in srcs.items():
        if open(p, encoding="utf-8").read() != t:
            open(p, "w", encoding="utf-8").write(t)
    with open(SNAPSHOT, "w", encoding="utf-8") as f:
        json.dump(snap, f, indent=0, sort_keys=True, ensure_ascii=False)
        f.write("\n")
    print("rewrote %d descriptions" % changed)


if __name__ == "__main__":
    main()
