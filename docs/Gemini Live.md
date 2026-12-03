# Gemini Live backend

An optional voice backend that talks to Gemini directly over one streaming WebSocket instead of going wake word -> STT -> Hermes -> TTS. Hermes stays the default and the fallback; Settings > "Gemini Live voice" switches it. The choice is read each time the voice loop starts, and flipping it restarts a running loop.

## Flow
wake word (Vosk) releases the mic -> `RunLiveSession` opens `GeminiLiveClient` -> mic PCM (16 kHz) goes up, speech (24 kHz) streams back into `AudioTrackLiveOutput` and plays as it arrives -> tool calls run on the phone through the same capability registry the bridge uses -> after silence (default 25 s) or `end_conversation` the loop returns to waiting for the wake word.

## Where things live
| Piece | Module |
| --- | --- |
| `LiveSession`, `LiveAudioIn/Out` ports, `RunLiveSession`, `LiveToolBridge`, `LivePrompt`, `PcmLevel` | `:core:domain` (`domain/live`) |
| `LiveConversationLoop`, `VoiceLoop`, `SwitchingVoiceLoop` | `:core:domain` (`domain/voice`) |
| `GeminiLiveProtocol` (JSON codec), `GeminiLiveClient` (OkHttp WebSocket) | `:core:network` (`data/live`) |
| `AudioRecordLiveInput`, `AudioTrackLiveOutput`, `LiveSettingsStore` | `:core:data` (`data/live`) |
| Settings section | `:feature:settings` (`LiveSettingsViewModel`) |

## Tools and skills
Gemini gets everything Hermes has on the phone side.
- **All phone tools.** Every bridge tool (156 today) is declared, except `tts_say` (it would speak over the model's own voice). The declarations come to about 12k tokens. Settings > "All phone tools and skills" can switch to a lean set of about 35 (`LivePrompt.HOT_TOOLS`) if setup or first reply ever feels slow.
- **Free-form parameters.** The server rejects empty object schemas, so 14 free-form parameters (HTTP headers, avatar bones, intent extras, `ui_show` screens, routine definitions, ...) are declared as JSON strings and parsed back into objects before the tool runs (`LiveToolBridge.prepare`). `RealToolSchemasTest` checks a snapshot of the phone's real tool list (`core/domain/src/test/resources/bridge-tools.json`) against the server's rules; refresh the snapshot when tools are added.
- **Skills.** The 30 Hermes skill guides (`hermes-skills/deskbot/<skill>/SKILL.md`) are packaged as app assets. The system prompt lists them (id and one line) and the built-in `read_skill` tool returns a full guide on demand, so only the guides in use cost tokens. The prompt tells the model to drop the `deskbot_` prefix from tool names and to use the `shell` tool where a guide says "terminal".
- **Safety.** Every call still goes through the kill switch and the same deny-lists as Hermes' calls (the shell tool keeps its guard). Only declared tools run.
- **Not available.** Hermes-only abilities: its memory, scheduled jobs, MCP tools and its own web tools. Gemini's Google Search is not switched on.

## Decisions
- **Tools.** Only a hot set (`LivePrompt.HOT_TOOLS`, ~35) is declared; every declaration costs prompt tokens each turn. `end_conversation` and `look` are built in. Calls obey the kill switch.
- **Vision.** No continuous video (sessions with video are capped at 2 minutes). The model calls `look` (front or back camera) and one JPEG is sent.
- **Echo.** Half-duplex by default: the mic is muted while the bot talks plus a 350 ms tail, so it cannot interrupt itself on the phone speaker. Turn it off in Settings to allow barge-in (relies on the system echo canceller).
- **Long sessions.** Context-window compression and session resumption are on; a clean close with a resumption handle reconnects up to 3 times.
- **Lip sync.** The mouth follows the loudness of the Live audio (`PcmLevel`), merged with the TTS mouth.
- **Secrets.** The API key lives in DataStore (`live_settings`) only. It is placed in the WebSocket URL for the connection and redacted from error text; never log the URL.

## Facts to re-verify on the device
The model id (`gemini-3.8-live`), the voices, and the exact setup fields come from Google's docs as read on 2026-11-25. If the server rejects the setup, the error text from the close frame is shown in the Error state and logged (`DeskbotLive`).

## Debug > API calls
Debug has an "API calls" tab listing every exchange, newest first, with source filters (Hermes, Gemini Live, Bridge), expandable request and response, Copy shown, and Clear log.
- **Hermes:** each chat request body and the full streamed reply (images collapsed to a size marker).
- **Gemini Live:** the session open (setup and confirmation), each tool call with its result, one entry per spoken turn (what was heard, what was said), camera frames, close and error reasons, and one running audio-volume entry per connection (audio is never logged per chunk).
- **Bridge:** every call Hermes makes to the phone, with arguments and result.
The log is in memory only (300 entries, 4,000 characters per field), so it is empty after the app restarts. Keys and tokens are masked (`ApiRedactor`) and long base64 payloads are collapsed.

## Voice wave (bottom right)
While a live conversation runs, a pill in the bottom-right corner (above every screen) shows a scrolling bar histogram in the style of Gemini Live's bottom visualizer. It draws the user's microphone only, never the speaker: blue bars follow how loud you are, near-flat bars mean nothing is heard. It is hidden when no conversation is running. In half-duplex mode (default) the mic reads as muted while the bot talks, so the bars stay flat then.
- Logic: `WaveModel` (mode, history, bar height) and `RunLiveSession.micLevel/active` in `:core:domain`; drawing: `LiveWave` in `:feature:voice`. The level is collected inside the pill so only it redraws at mic rate.
- Tuning: `RunLiveSession.MIC_GAIN` (mic scaling) and `WaveModel.SPEECH_THRESHOLD`.
- Debug builds can preview it without a session: `adb shell am start -n com.rishitgoklani.hermes_front_mobile/.MainActivity --ez wave_demo true`.

## Avatar voices
Each avatar gets its own voice (Gemini voice, speaking style and playback pitch), chosen from the model and overridable on the Avatars screen; see [Avatar voices](Avatar%20voices.md). Settings > "Match voice to avatar" switches it off.
## Voice control
- **Wake phrases.** "hey lucy" and "hey bot" (`WakePhrases`; a list stored under `wake_phrases` in the `deskbot` preferences overrides it, comma separated). Every phrase must be words the offline Vosk model knows: "lucy" and "bot" are in its vocabulary, "deskbot" is not.
- **Interrupting.** While the bot speaks, a tap on the wave or on the face cuts the speech and drops the rest of that answer; the conversation stays open and the microphone reopens. A long-press on the wave ends the conversation. The Hermes voice stops talking on the same tap.
- **Audio focus.** While the bot speaks it holds transient may-duck focus (`SpeechFocus`, `AndroidAudioFocus`): music ducks and returns. Audio is declared USAGE_ASSISTANT + speech (still on the media volume). If focus is refused or taken away (a call, another player) the speech stops.
- **Phone calls.** While the phone rings or is in a call (AudioManager mode; pushed on Android 12+, polled before), listening and any live conversation stop and come back afterwards if they were on (`PauseVoiceDuringCalls`). The saved on/off choice is not changed; the kill switch and safe mode stop the resume.
- **Pause upload when quiet** (Settings, default on). `MicGate` keeps sending for 1.2 s after the last speech (so the server still hears the silence that ends a turn), sends `audioStreamEnd` once, then uploads nothing until speech returns, releasing a 450 ms pre-roll first so no syllable is lost. The speech threshold is relative to an adaptive noise floor.
- **Captions** (Settings, default on). Small fading subtitles on the face for both backends (`Captions`, `CaptionOverlay`), a polite screen-reader live region.
- **Failures.** `LiveFailure` classifies close and HTTP errors: bad key (401/403), quota (429), unknown model (404) stop at once with a plain notice; network errors keep the reconnect budget. A tap with no key shows a notice.
- **After a reboot** Android refuses the microphone service type to a background start. The app then posts "Tap to start listening" instead of running a loop that hears silence; opening the app re-promotes the service.

## When Gemini fails

If a Live conversation fails and Hermes is set up, the app says so and takes that turn with the Hermes voice loop. Later wake-ups go
straight to Hermes until the cause has had time to pass: 30 s after a network failure, 5 min after a quota error, 10 min after a
rejected key or unknown model. Saving new Gemini settings tries Gemini again at once.

Wake phrases are set in Settings (comma separated, at least two English words each) and apply to both voices.
