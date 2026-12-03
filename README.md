# Deskbot — Android body for a Hermes Agent desk robot

An Android phone becomes a desk robot. It was built for a dedicated, rooted phone, and also runs on a **stock phone with Hermes on your computer or server** ([guide](docs/guides/remote-hermes.md)) or with Gemini Live alone. **Hermes Agent** (running in Termux on the same phone) is the brain. This app is the body: a full-screen animated face or 3D avatar, a voice loop, camera, screen control and about 163 phone tools that Hermes calls through a local bridge.

```
Hermes (Termux) --deskbot-phone plugin--> Bridge 127.0.0.1:8643 --> Android app (~163 tools)
Android app --OpenAI-compatible API (SSE)--> Hermes 127.0.0.1:8642 (chat, images, local time context)
```

| | |
| --- | --- |
| ![Eyes face](docs/screenshots/eyes-neutral.png) | ![3D avatar with clock](docs/screenshots/avatar-idle.png) |
| The face is the whole app: full screen, time, date and battery on it. | A VRM avatar can be the face instead. |

## Contents
- [Screenshots](#screenshots) · [What it does](#what-it-does) · [Quick start](#quick-start) · [Docs](#docs)
- [Architecture](#architecture) · [Testing](#testing-and-verification) · [Safety](#safety) · [Status](#status)

## Screenshots
Everything below was captured from the real phone.

| Happy | Love | Cry reaction |
| --- | --- | --- |
| ![](docs/screenshots/eyes-happy.png) | ![](docs/screenshots/eyes-love.png) | ![](docs/screenshots/eyes-cry.png) |

| Angry | A card Hermes built (generative UI) | Hermes posed the avatar itself |
| --- | --- | --- |
| ![](docs/screenshots/eyes-angry.png) | ![](docs/screenshots/a2ui-card.png) | ![](docs/screenshots/hermes-posed-avatar.png) |

| Avatar blushes when tapped | Tears (cry reaction) | Hearts (love mood) |
| --- | --- | --- |
| ![](docs/screenshots/avatar-tap-blush.png) | ![](docs/screenshots/avatar-tears.png) | ![](docs/screenshots/avatar-hearts.png) |

| Agent-written pose (no built-in motions) | Agent keyframe animation | VRM animation clip |
| --- | --- | --- |
| ![](docs/screenshots/avatar-agent-pose.png) | ![](docs/screenshots/avatar-agent-animation.png) | ![](docs/screenshots/avatar-vrma-clip.png) |

| Avatar catalog (OpenSourceAvatars) | Avatar library: installed, optimized, removable |
|---|---|
| ![](docs/screenshots/avatar-catalog.png) | ![](docs/screenshots/avatar-library.png) |

| Hidden menu (swipe in from the left) | Voice screen |
|---|---|
| ![](docs/screenshots/hidden-menu.png) | ![](docs/screenshots/voice-screen.png) |

| Floating face bubble over other apps | Picture-in-picture face | Annotation overlay |
| --- | --- | --- |
| ![](docs/screenshots/floating-bubble.png) | ![](docs/screenshots/picture-in-picture.png) | ![](docs/screenshots/overlay-draw.png) |

## What it does
Everything the app has today. Per-feature status for the 384 catalogued features is in **[docs/FEATURES.md](docs/FEATURES.md)**.
Items marked † are built and unit-tested but not yet confirmed by use on the phone.

### Two voices
- **Hermes voice:** wake phrase (offline Vosk), speech-to-text, streaming reply from Hermes, sentence-by-sentence text-to-speech, "stop" to barge in, a kill phrase, and a camera frame when you ask "what is this?".
- **Gemini Live:** a full-duplex voice conversation that can call the phone tools and read the skill guides, look through the camera on request, and survive reconnects. The model is told about app state as it changes. Details: [docs/Gemini Live.md](docs/Gemini%20Live.md).
- **Hand-off† :** Gemini Live gives long multi-step jobs to Hermes (`hermes_task`: start, status, reply, cancel), keeps talking meanwhile, and relays Hermes's questions back to you.
- **Fallback† :** if Gemini Live fails and Hermes is set up, Hermes takes the conversation.
- **Controls:** wake phrases editable in Settings† ("hey lucy", "hey bot"), tap the wave or face to interrupt†, long-press to end†, captions†, music ducks while the bot talks†, listening pauses during phone calls†, microphone upload pauses when quiet†.

### Face and presence
- Full-screen eyes face: 15 moods, 18 reactions, effects (tears, blush, hearts, sparkles, zzz), `<expr .../>` tags in replies, idle behaviours, night sleep, touch reactions, quick actions, clock, date and battery.
- Lip sync, picture-in-picture face, floating face bubble, on-screen annotations, lock-screen display.
- Presence: face counting (no identity, frame discarded), eyes follow a face, arrival and departure from camera, sound, motion and visual change, spoken greeting.

### Motion reactions†
- Reacts to being picked up, knocked, tilted, put down, shaken (dizzy, then annoyed), dropped, turned face down or upside down, and rocked.
- The 3D avatar's body and hair follow the phone's tilt. Spin detection needs a gyroscope.
- The model knows about recent movements; routines can trigger on them. Switch: Settings, "React to movement". Details: [docs/motion.md](docs/motion.md).

### 3D VRM avatar
- Native OpenGL ES engine (no WebView) with VRM 0.x/1.0, spring-bone hair and cloth, VRMA clips, facial expressions, gaze and lip sync.
- Library with swipe between avatars, `.vrm` upload, and the licence-checked [OpenSourceAvatars](https://www.opensourceavatars.com) catalog. Large models are shrunk to fit memory; a model that crashes the app is rolled back.
- The agent can move any bone (`avatar_bones`, `avatar_pose`, `avatar_animate`).
- **Voice per avatar†:** chosen from the model's traits (voice and pitch), with an override and preview: [docs/Avatar voices.md](docs/Avatar%20voices.md).
- **Personality per avatar†:** manner and catchphrases that match the voice, editable on the Avatars screen.
- **Floating avatar†:** when the app is minimised the 3D avatar sits bottom right over other apps, with no background; drag, tap or long-press it.

### Phone control (about 163 bridge tools)
- Screen and input: accessibility tree, tap, swipe, drag, type, back and home, screenshot, OCR, highlight, wait-for.
- Apps and system: open, stop and list apps, settings, radios, volume, brightness, torch, vibration, alarms, timers, clipboard, intents, root shell (deny-listed and audited).
- Messages and life: notifications (read, rank, act, history, one-time codes), SMS, call log, contacts, calendar, location, places and geofences, reminders.
- Camera and sound: photos, video, time-lapse, code and document scanning, object counting, audio recording, sound and visual watchers.
- Files and network: file tools, archives, notes, downloads, LAN scan, Wake-on-LAN, DNS, port check, MQTT, HTTP, local folder server.
- Automation: event routines, macros, **teach by showing†** (your own taps become a replayable macro), self-test, health score, safe mode.

### Agent virtual screen
- The bot gets its own Android display to open and drive apps while you keep using the phone (`vscreen_open`, `observe`, `act`, `close`, `status`). Needs root and Android 13+.
- A small live window shows what it is doing, with **Take over**, **Hand back**, **Open on my screen** and **Stop**; it states a short plan and reports progress.
- Enforced in code: it never acts on your screen, never opens payment or banking apps, stops before paying, and leaves PIN and OTP screens to you.
- Opening, tapping, takeover and stop are verified on the test phone with Settings; Hand back with a real finger and the spoken progress still need a person. Details: [docs/virtual-screen.md](docs/virtual-screen.md).

### Meeting notes†
Offline transcription on the phone (no audio saved), a summary with action items, and a red recording bar with Stop.

### Generative UI (A2UI)
Hermes composes native cards, forms, toggles, sliders, gauges and timers on the face screen.

### Works without root, or with Hermes elsewhere†
- Stock phone support: root is detected, each tool is classified, and tools fall back or are hidden truthfully. A **Phone setup** page shows every permission with its live status.
- Remote Hermes on your computer or server through an outbound relay with token proof and TLS, paired under **Connect Hermes**: [guide](docs/guides/remote-hermes.md).

### Hermes skills
384 skill sections in 30 skill folders (`hermes-skills/deskbot`), one per feature in `docs/Feature catalog.md`.

### Evals
Every tool, every built feature and long multi-step tasks, on both Gemini Live and Hermes, with a dry-run mode on the phone and a hard stop before any payment: [docs/evals.md](docs/evals.md).

## First run and production polish
- **First-run introduction** (skippable, shown once, replay from Settings): what Deskbot is, grouped permission explanations (microphone, camera, notifications) and a Hermes *Test connection* button.
- **Last crash** in Debug: the app records uncaught exceptions to a size-capped file with secrets redacted; view, copy or clear it from the hidden menu.
- **Avatar library states**: loading, empty (Upload / Browse catalog), inline import errors, BROKEN entries with Retry and Remove, success messages.
- **Settings**: Display quality (Auto, Low, High), Gemini Live options and an About block.
- **Leaner release build**: R8 shrinking and memory trimming under pressure†.
- **Accessibility**: content descriptions, 48 dp targets, live announcements for mood and Hermes status, font-scale friendly.
Details in [docs/SETUP.md](docs/SETUP.md).

## Quick start
**Stock phone, remote Hermes (no root):** build and install the APK, allow what you want under **Phone setup**, run the relay and the `deskbot-remote` plugin from `hermes-plugins/` next to Hermes, and pair under **Connect Hermes**. Full steps: [docs/guides/remote-hermes.md](docs/guides/remote-hermes.md). Without root the `shell` tool is not offered and eight tools do less. Store-release blockers are listed in [docs/distribution.md](docs/distribution.md).

**Rooted desk phone:**
With a rooted phone that has Termux and Hermes, connected over adb:

```sh
./scripts/setup_device.sh
```

This builds and tests, installs the app, applies permissions, installs the Hermes skills, sets up the Termux scripts and packages (`openssh rsync ffmpeg nmap tesseract`) and syncs the bridge token. Then restart the Hermes gateway so it sees the tools. The full walkthrough, safety notes and troubleshooting table are in **[docs/SETUP.md](docs/SETUP.md)**.

## Docs
| Doc | What |
| --- | --- |
| [docs/SETUP.md](docs/SETUP.md) | Setup guide: prerequisites, install, Hermes link, Termux extras, safety, troubleshooting |
| [docs/guides/](docs/guides/README.md) | How-tos: open the Hermes dashboard from your PC (USB tunnel or SSH tunnel), with each step explained |
| [docs/FEATURES.md](docs/FEATURES.md) | Every feature and bridge tool by skill group, with status (generated) |
| [docs/Feature status.md](docs/Feature%20status.md) | Per-feature status table (generated) |
| [docs/Feature catalog.md](docs/Feature%20catalog.md) | The 384-feature catalog |
| [docs/Architecture.md](docs/Architecture.md) | Architecture and where a new capability goes |
| [docs/Tab 1.md](docs/Tab%201.md) | The original project plan |
| [CLAUDE.md](CLAUDE.md) | Module rules, SOLID and patterns, testing policy, Hermes contracts |
| [THIRD_PARTY.md](THIRD_PARTY.md) | Libraries and bundled code with licences |

## Architecture
Multi-module clean architecture; dependencies point inward.

| Path | What |
| --- | --- |
| `app/` | Wiring only: DI container, tool catalog, immersive face UI, foreground service, boot receiver, share target |
| `core/domain` | Pure Kotlin: use cases, ports, capabilities (tools), face/persona engine, avatar pose model, A2UI model, routines, safety |
| `core/network` | Hermes client (SSE), bridge server and protocol, HTTP/LAN/MQTT/download tools |
| `core/data` | Android adapters: accessibility, notifications, camera, speech, wake word, sensors, overlays |
| `core/testing` | The one shared set of fakes |
| `engine/vrm` | The in-house VRM engine, pure Kotlin and JVM-tested: GLB/VRM 0.x and 1.0 parser (compact vertex packing, sparse morph targets), rig, pose/animation driver, VRMA clips, spring-bone physics, model slots (active + staged), frame pacing, memory policy |
| `engine/vrmgl` | The OpenGL ES 3.0 side: toon shader variants, GPU upload, RGB565 textures, bone-texture skinning for GPUs with few uniforms, the GL view |
| `feature/face` `chat` `voice` `settings` `a2ui` `avatar` | Compose screens; the avatar module drives the native VRM engine (no WebView, no JavaScript) |
| `hermes-skills/` | The Hermes skills and `tools.txt` |
| `scripts/` | Setup, permission grants, Termux scripts, verification harnesses, doc generators |

Patterns in use: ports and adapters, strategy and decorator (deny-list and audit around the shell), registry (capabilities, A2UI components), command (macros), state machine (bot state), observer (StateFlow).

## Testing and verification
```sh
./gradlew test testDebugUnitTest assembleDebug     # JVM domain tests + Android unit tests + build
python3 scripts/verify_recipes.py                   # runs read-only skill recipes on the phone (needs the app's bridge up)
python3 scripts/verify_hermes.py                    # real Hermes agent tasks end to end (15 of 16 pass)
python3 scripts/gen_feature_status.py && python3 scripts/gen_docs.py   # regenerate the status and feature docs
sh scripts/avatar_stress.sh "/sdcard/Download/Big.vrm" 3                 # import a model N times, check the app survives (needs the phone)
sh scripts/avatar_golden.sh <library-id> <name>                       # pose the avatar and compare screenshots with docs/golden (needs the phone)
sh scripts/termux/test_watchdog_lib.sh                                # watchdog decision logic (any machine)
```
`FeatureCoverageTest` enforces that every catalog number has exactly one skill section and that every tool a skill names exists.

## Safety
Kill switch (phrase, volume-down ×3, tool; only the user resets it on the phone), a model cannot send an SMS in the same turn it was asked for, shell deny-list, audited tool calls, crash-loop safe mode, no multi-stroke gestures on Xiaomi hardware, secrets never in the repo or logs. Details in [docs/SETUP.md](docs/SETUP.md#8-safety).

## Status
384 catalogued features: **125 built**, **126 recipe verified**, **19 partial**, **101 recipe only**, **13 blocked** (hardware or modules this phone lacks). Most recipe-only features need other apps or accounts. See [docs/Feature status.md](docs/Feature%20status.md).

## Licence
Application code: see the repository. Third-party libraries and bundled files are listed with their licences in [THIRD_PARTY.md](THIRD_PARTY.md).
