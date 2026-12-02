# Motion reactions

The face and the 3D avatar react to how the phone is moved. Switch: Settings, "React to movement" (on by default).

## Continuous (3D avatar, also the floating one)
The body leans back toward upright when the phone tilts, and hair and cloth swing toward world down and lag behind jolts.
Path: `MotionSource` -> `SwayTracker` (screen coordinates, adapts to a phone resting on a stand) -> `VrmGlView.setMotion` -> `MotionInfluence`.

## Events (face and avatar)
| Movement | Reaction | Says |
|---|---|---|
| pick up, knock, tilt, put down | startle, glance, look around, sigh | |
| shake | dizzy; angry on the third shake within 30 s | on the third |
| fall or toss | startle, scared | yes |
| face down, then face up | sleepy, then a wink | |
| upside down | confused | yes |
| gentle rocking | sleepy | |
| fast spin (gyroscope only) | dizzy | |

Spoken lines are at most one per 20 s and never during a conversation, a call, a meeting recording, safe mode or with the kill switch on.
Every event also reaches event routines (`trigger.kind`, e.g. `shake`, `facedown`) and presence. The model sees `app_state` section `motion`;
a live conversation is told about shakes, falls, flips and spins.

## Sensors and power
Accelerometer: fast (about 50 Hz) with the screen on, about 5 Hz with it off. Gyroscope: only if the phone has one, only with the screen on.
The Redmi test phone has no gyroscope, so spin detection is unit-tested only.

To add a movement: add a `MotionRecognizer` to `MotionPipeline`, a value to `MotionKind` and a response in `MotionReactionPolicy`.
