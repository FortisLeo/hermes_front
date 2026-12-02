# Distribution notes: what stands between this build and the Play Store

The app is built for sideloading. Nothing below has been removed; this lists what a store release would have to change. Check each against the current Play policy before submitting: policies change, and this list was not reviewed by Google.

## Manifest entries that block or need special approval

| Entry | Why it is a problem | Tools that use it | In a store flavour |
| --- | --- | --- | --- |
| `READ_SMS`, `SEND_SMS` | SMS permissions are restricted to default SMS or assistant handlers with an approved declaration. | `sms_read`, `sms_send`, `otp_latest` (SMS part) | Remove; send through `intent_start` (the user taps Send). |
| `READ_CALL_LOG` | Same restricted group. | `call_log` | Remove. |
| `MANAGE_EXTERNAL_STORAGE` | "All files access" is only approved for file managers, backup and similar apps. | `file_*`, notes, scans, recordings in shared storage | Remove; app folder plus the system file picker. |
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO` | Photo and video permissions policy: broad access needs a core use case. | `media_search` | Remove; use the photo picker. |
| `QUERY_ALL_PACKAGES` | Allowed only where seeing all apps is core. | `app_list`, `app_open`, `app_info`, `package_info` | Replace with `<queries>` for launcher intents. |
| Accessibility service | The AccessibilityService API needs a declaration, prominent disclosure and consent, and Play restricts using it for automation that is not accessibility, especially actions an AI initiates by itself. Expect rejection. | `ui_*`, `screen_state`, `screenshot`, the volume-key kill combo, foreground-app events | Remove the service; keep voice and tool kill switches. |
| Notification listener | Needs a clear core use and disclosure. | notification tools, `now_playing`, `otp_latest` | Keep only with disclosure, or remove. |
| `REQUEST_INSTALL_PACKAGES` | Reserved for apps whose core purpose is installing packages; Play also forbids self-update outside Play. | self-update plans | Remove. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Only for a few listed use cases. | Phone setup | Remove; link to the battery settings list instead. |
| `USE_EXACT_ALARM` | Only for alarm clock and calendar apps. | timers, alarms | Remove; keep `SCHEDULE_EXACT_ALARM` or inexact alarms. |
| `USE_FULL_SCREEN_INTENT` | Granted by default only to calling and alarm apps. | lock-screen answer | Remove or request at run time. |
| `FOREGROUND_SERVICE_SPECIAL_USE` | Reviewed case by case; needs a written justification. | the always-on service | Justify, or use `connectedDevice`/`microphone` only. |
| `SYSTEM_ALERT_WINDOW`, `WRITE_SETTINGS`, `PACKAGE_USAGE_STATS` | Allowed with a visible core use; reviewers ask. | overlays, brightness, `app_usage` | Declare and disclose. |
| `WRITE_SECURE_SETTINGS`, `READ_LOGS` | Cannot be granted to a store app. Declared only for rooted or adb setups. | self-enabling services, `device_logs` | Remove. |

Also: running `su` (the `shell` tool and root fallbacks) conflicts with the device and network abuse policy; downloading models at run time is fine, downloading executable code is not; microphone, camera, location, contacts and message data all need data-safety declarations and a privacy policy, including that audio goes to Google when Gemini Live is on.

## What a `store` product flavour would need

1. A `store` flavour dimension in `app/build.gradle.kts`, with `src/store/AndroidManifest.xml` removing the entries above (`tools:node="remove"`), including the accessibility service declared in `core/data`.
2. A flavour-specific tool list: register only the capabilities that flavour can back. The root classification (`ToolRootNeeds`) shows the pattern: a table per tool, tested against the tool snapshot, that the registry and the model-facing lists read.
3. `RootAccess` bound to "never rooted", so no `su` is ever started, and the root fallbacks become the only path.
4. Phone setup and onboarding fed only the items that flavour declares (`AndroidPhoneAccess` returns `NotNeeded` for the rest).
5. Updated model briefing and skills so neither promises removed tools.
6. A release signing key, an app bundle with the ABIs you intend to support (today `arm64-v8a` only), a privacy policy, and in-app disclosures before accessibility, notification and microphone access.
