# Avatar voices

Each 3D avatar sounds like the character it shows. Eyes mode keeps the voice chosen in Settings.

## How a voice is chosen
1. **Classify once.** `AvatarVoiceClassifier` (`:core:domain`, `domain/avatar/voice`) scores traits read from the model's glTF JSON: names (title, library name, author, percent-decoded and Japanese), VRoid material prefixes (`F00_` female base), part names (skirt, bust, ribbon, beard...), expression and mesh layout (single low-poly mesh with about six expressions = mascot), and body proportions from the rest pose. The result (archetype plus confidence) is remembered in `filesDir/avatar_voices.json`, so a model is read once.
2. **User override.** The Avatars screen shows `Voice: <archetype> (auto)` on each card. The menu picks another archetype, returns to Auto, or plays a short preview through Android TTS.
3. **Tuned per avatar.** `VoiceProfiles.of(archetype, avatarId, ...)` uses a stable hash of the avatar id to pick one of 3-4 suitable Gemini voices and a pitch inside the archetype's range. Two lady avatars differ, yet each avatar always sounds the same.
4. An unsure guess (confidence under 0.35) keeps the Settings voice rather than a wrong character.

| Archetype | Gemini voices | Playback pitch | Style |
| --- | --- | --- | --- |
| Anime girl (lady avatars) | Leda, Zephyr, Laomedeia, Autonoe | 1.08-1.16 | bright, bubbly anime heroine |
| Big character (absurd, creature, mascot) | Algenib, Charon, Orus, Alnilam | 0.80-0.88 | deep, booming, theatrical |
| Lady, Man, Boy, Kid, Robot | see `VoiceProfile.kt` | | |

Results on the seven installed test avatars: Fern, Haruna and Iroha = anime girl; Cool Banana, Skull and Muscle Pigeon = big character; ChoninA0_Free = man.

## Where it applies
- **Gemini Live:** at the start of a conversation the profile sets the prebuilt voice, a short `YOUR VOICE` section of the system prompt, and the speaker's playback pitch (`AudioTrack` playback params). Fast low-latency tracks reject pitch changes, so a shifted voice uses a normal-mode track with a larger buffer; if the device refuses, it logs once and uses pitch 1.
- **Switching avatar mid-conversation:** the pitch changes at the next utterance and the model gets a silent `[app state: voice]` note with the new style. The base Gemini voice and the prompt are fixed for an open session, so a new base voice applies from the next conversation (a resumed session is not assumed to accept a changed `speechConfig`; not verified against Google's docs).
- **Hermes path:** Android TTS rate and pitch = persona value x the profile's TTS multipliers, re-applied when the face changes.
- **Settings > Gemini Live > Match voice to avatar** (default on). Off = the fixed Settings voice, pitch 1.
- `app_state` section `voice_style` reports the current archetype, Gemini voice and pitch.

## Not done / needs the device
- Pitch shifting on the real speaker and how the voices sound are unheard; listen on the phone.
- Optional model-assisted classification for unsure avatars (a Gemini call with the avatar poster) is not built: heuristics stand alone.
- No `voice_style` tool yet ("use a deeper voice"); the override is in the UI only.

## Personality

Each avatar also has a character: a manner and a few favourite expressions that go with its voice archetype, varied by the avatar's id. It is added to the Gemini Live prompt (`YOUR PERSONALITY`) and to Hermes' system context, and follows an avatar switch. Avatars > Personality lets you rewrite it (600 characters) or go back to automatic. It changes how the bot talks, never what it may do. "Match voice and personality to avatar" in Settings turns both off.
