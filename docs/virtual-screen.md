# Agent virtual screen

Deskbot gets its own Android display. It opens and drives apps there while the user keeps using the phone, the user watches it in a small window, and can take over or stop it. Needs a rooted phone and Android 13 or newer.

## How it works

```
tools (vscreen_*)  ->  use cases (domain/vscreen)  ->  RemoteVirtualScreen  ==pipe==>  screen host (root process)
preview window     ->  session (state, rules)                                           trusted virtual display
```

The host is a class in our own APK, started with `su 2000 -c "CLASSPATH=<apk> exec app_process /system/bin <VScreenHostMain>"` (the shell user; plain `su` if switching user is not allowed). It speaks one JSON object per line on stdin/stdout, so there is no socket, port or token: only the process that started it can talk to it. When the pipe closes (screen closed, app died) or nothing asks for 15 minutes, the display and everything on it are destroyed.

| Operation | Mechanism |
| --- | --- |
| Create | `DisplayManager.createVirtualDisplay` with an `ImageReader` surface; flags public, own content only, supports touch, destroy content on removal, trusted, own display group, no touch feedback, own focus, never steal top focus |
| Keyboard | `IWindowManager.setDisplayImePolicy(id, HIDE)`; a display where this fails is not used |
| Launch | `am start -W --display <id> -f 0x18000000 -n <component>` (new task, multiple task) |
| Touch, keys | `InputManagerGlobal.injectInputEvent` with the display id set; one finger only |
| Text | `ACTION_SET_TEXT` on the focused field of that display; key events as fallback |
| Picture | latest `ImageReader` frame as JPEG |
| UI tree | 1. the app's accessibility service (`getWindowsOnAllDisplays`); 2. a short-lived `UiAutomation` in the host that does not suspend other services |
| Move, remove tasks | `am display move-stack`, `am stack remove`, `am stack list` |

The wire protocol has no display parameter: the host can only act on the display it created, so no call can land on the user's screen.

## Tools

| Tool | Does |
| --- | --- |
| `vscreen_open` | `app`, optional `goal` and `plan`; creates the screen if needed, opens the app, returns the elements and an `observation_id` |
| `vscreen_observe` | elements and a new `observation_id`; `screenshot=true` adds a picture (sent to Gemini Live as a frame) |
| `vscreen_act` | `tap`, `long_press`, `swipe`, `type`, `key`; needs the latest `observation_id`; optional `step_done`, `note`, `confirm` |
| `vscreen_close` | destroys the screen |
| `vscreen_status` | whether it is open, which app, who holds it |

All five are root-only (`ToolRootNeeds.REQUIRED`): hidden without root, and a call says the phone is not rooted. In eval mode observe and status read for real; open, act and close are faked in the dry profile and real in the UI profile.

## Rules enforced in code

- **Never the user's screen.** An app that is on the user's screen is not opened; a single-instance app that already has a task is not opened; after a launch the task list is checked, a moved user task is put back and a copy that landed on the main screen is removed. A failed launch is never retried without a display. The main-screen `ui_*` tools read and click only display 0, even when a virtual screen window is "active".
- **Stale actions are rejected.** Every action names the latest observation; the screen is read again, and a different app or a different element under a coordinate refuses the action. A takeover, hand back or close voids all observations.
- **Payment hard stop.** A target that reads like Pay, Place order or Buy now (the element, the button around the point, either end of a swipe, Enter or a newline on such a screen) is never touched on the first request, even with `confirm=true`. Only an identical second request with `confirm=true`, at least 4 seconds later and within 2 minutes, goes through, once. A handover cancels it. Eval mode refuses outright.
- **Secrets stay with the user.** A screen asking for a UPI PIN, OTP or CVV, or a focused password or PIN field, refuses every action except Back, whatever is confirmed.
- **No blind taps.** A screen with no readable element is not touched.
- **Off-limit apps.** Payment, wallet and banking apps, root managers, terminals, package installers, permission controllers, password managers and Deskbot itself are never opened; if one comes up on the screen (a payment intent, say) it is neither read nor touched. The list is in `VScreenAppPolicy` and matches by package, so an unlisted bank app with an unusual package name is only covered by the payment and secret rules.
- **No side doors.** The `shell` deny-list blocks `input -d/--display`, `am start --display N` and `am display move-stack`.
- **Kill switch** closes the screen at once and refuses the tools until reset on the phone.
- **Watchable.** No agent operation without the overlay permission, or while the phone is locked or asleep. A screen nobody used for 10 minutes is closed.
- **Audit.** Every call goes to the audit log.

## Watching and taking over

A small window shows the live picture, the app and the progress, with **Take over** and **Stop**.

- **Take over**: the agent is refused ("You have taken over my virtual screen..."), including observing. The picture grows and takes your taps and swipes, with **Back**, **Hand back**, **Open on my screen** (moves the app to your real screen, with your keyboard, and closes the virtual one) and **Stop**.
- **Stop**: destroys the screen; the agent may not reopen it for 30 seconds.
- The agent cannot press the window's buttons: main-screen taps inside the window are refused, and Hand back and the picture only accept touches from a real touchscreen.

## Plan, then progress

`vscreen_open` takes a short plan (up to 8 steps); `vscreen_act` marks finished steps. The window shows "Step 2 of 4". In a Live conversation the result asks the model to say the line. When Hermes works over the bridge the app speaks it (not during a live conversation), at most every 8 seconds apart from the plan and the last step. A model silent for 5 actions is reminded.

## Verified on the test phone (Redmi, Android 16, KernelSU)

Checked with the APK pushed to `/data/local/tmp` (not installed), debug and R8 release builds:

- Trusted display created as the shell user and as root; top focused display stays 0; no keyboard on the main screen.
- Settings launched on it; tap, swipe, Back, typing with non-ASCII text, picture, element tree (about 200 ms) all scoped to it.
- `am start` on a missing display throws `SecurityException`: no fallback to the main screen.
- A plain `am start` of an app with a task elsewhere **moves** it; with `-f 0x18000000` a second task is created and the first stays. This is why launches use those flags and are verified.
- Destroying the display, or just closing the pipe, removes its tasks; nothing jumps to the main screen and no process is left.
- Moving a task between displays and removing it.
- The use cases end to end against the phone: open with plan, stale id rejected, tap, Back, swipe, observe with picture, takeover refusal, user Back, hand back, close.
- `uiautomator dump --windows` also sees the display, but it unbinds accessibility services while it runs, so it is not used.
- An element tree read during a page slide gives wrong coordinates, so an observation waits until two reads agree.

Checked with the installed debug app through the tool bridge (Settings only):

- The app starts the host through its own `su` as the shell user; most element trees come from the accessibility service; top focused display stays 0 and no keyboard appears; main-screen `ui_tree` still reads Deskbot.
- 12 of 12 opens with a plan survive; stale ids are refused; tap, Back, swipes, typing and observe with a picture work.
- The preview window shows the live picture, progress, Take over and Stop. After Take over, observe, act, open and close are refused; main-screen taps on the window and `input -d` are refused; injected taps on the picture and on Hand back are ignored.
- Open on my screen moves the app to the phone and closes the virtual screen; Stop closes it and refuses a reopen for 30 seconds; close leaves no host process.

Still to be checked by a person: a real finger on Hand back and on the picture, spoken progress, the locked-phone and missing-overlay-permission refusals, and the kill switch on the device.

A bug found this way: the preview's picture request was cancelled by a progress update, and the client dropped the host (and so the display) on any cancellation. A sent request is now always finished, a time-out is reported as a stopped screen, and no operation reports success without asking the host that the display is still there.

## Limits

- Root and Android 13+ only; no Shizuku path.
- One virtual screen, 720x1280 at 280 dpi, portrait. Landscape apps are letterboxed.
- Apps that refuse a second display, force the main screen or can only run once are refused rather than moved. Secure windows (`FLAG_SECURE`) show black pictures.
- The tree is the only perception (no OCR on this screen yet); canvas and game screens are refused as blind.
- Apps share their data with the main screen: what the agent changes there is real.
- While you hold the screen there is no keyboard on it; use "Open on my screen" to type.
- Pictures and files produced by a task are not yet added to the chat history.
- No wait-for-condition tool; the model observes again.

## What came from where

| Project | License | Taken |
| --- | --- | --- |
| [Agent-VScreen](https://github.com/kilolonion/agent-vscreen) `a759e70` | MIT | Adapted in `FrameworkHostActions`: system context in an `app_process` helper, hiding the IME per display, injecting events with the display id. Same overall idea of a shell-owned trusted display with a floating takeover window. Its AGPL detector model and related material were not taken. |
| [android-virtual-screen](https://github.com/lejw0925/android-virtual-screen) `9df5853` | PolyForm Noncommercial | No code. Its public feature list was used as a checklist. |
| [Rungic](https://github.com/kevinzhow/Rungic) `5298938` | no license file | Ideas only, written from scratch: the assistant has its own screen, a short plan first and progress aloud, the user stays in control. |
