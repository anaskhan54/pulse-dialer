# Notes for coding agents

Tracked in git. `README.md` covers features, architecture, build and the root module;
this file has what the README leaves out. Keep it free of personal data, prompt text and keys.

## Hard rules

- **The GitHub repo is public.** Never commit or push without the owner asking for it in that moment.
- **Never publish, commit or paste anywhere:** the AI prompt, voice models, voice recordings, call
  recordings, the Gemini key, or any APK (it contains the prompt and the key).
- Private things live in `private/`, `local.properties`, `ksu_module_priv/*.apk` and on the phone. All are
  ignored by git. Before any commit, check the staged diff for the key, prompt text, names, numbers and
  emails. Commit with GitHub's no-reply address.
- Don't place, answer or simulate calls on the phone, and don't restart it, without asking first.
- Check that no call is active before installing: an install restarts the app and drops the AI.
- Only use a voice in calls if the person it belongs to agreed.
- Never delete the sibling folder `../my-voice`: it holds the only recordings and training results.

## State

- Version 1.7 (code 8). 1.6 and 1.7 (own voice, new talking style) are **not committed**: the working tree
  is the only copy of that code, so don't reset, clean or stash it.
- The APK is about 54 MB because of ONNX Runtime and Qualcomm's QNN libraries (README still says 6 MB).
- Not proven on a real call when this was written: 1.7 as a whole, interrupting the changed voice, and its
  fallback. A reboot with 1.6 or later has not been tested either.

## AI prompt

- Text: `private/assets/agent_prompt.json`, packed as an asset. Format: `DEFAULT` in `agent/AgentPrompt.kt`,
  which is also the fallback when the file is missing.
- Fields: `opening` (sent as the first user turn), `greeting` and `job` (one each for `ANSWER`,
  `HANDOVER`, `TASK`), `base` (with `%greeting%` and `%job%`), `note`, `history`.
- `{female|male}` in `base` picks the word form that fits the voice (`male` in the voice's `voice.json`).
- Order sent to Gemini: base, then the user's note, then the conversation so far (newest 12,000
  characters, marked as information only). The contact's name is not sent.
- The ready-made handover notes are in `call/InCallActivity.kt`.
- Any change needs a rebuild and an install.

What we learned about steering `gemini-live-1`:

- It has no setting for expressiveness; style comes from the prompt and the chosen voice.
- One ban in the middle of the prompt is ignored often. What worked: the rule as the first line, a short
  sample chat, a reminder at the end and in `opening`, and `temperature` 0.5 (`GeminiLive.kt`).
- Removing the ban and only describing the wanted form made it worse.
- It still slips sometimes. Test a change with about 10 pretend chats per situation (friend, stranger,
  handover, incoming) over the Live API on the computer, and count the slips. One chat proves nothing.
- Captions come from the model and can contain stray text such as a tool name.

## Changed voice (`voice/`)

The AI's voice can be converted to an installed voice, entirely on the phone:
Gemini (24 kHz) → 16 kHz → words + pitch → RVC → 24 kHz → `CallVoice` → the call.

- `VoiceModel`: the engine. 260 ms blocks, hears about 1.6 s. `front`, `low` and `high` run on the Hexagon
  NPU, `back` and `pre` on the CPU.
- `PitchFinder`: YIN pitch detection. `Resampler`: sample rates.
- `VoiceStream`: feeds a call; drops unspoken audio when the caller interrupts; falls back to Gemini's own
  voice if loading takes over 5 s, on an error, or after repeated gaps, so a call never goes silent.
- `VoiceChanger`: loads from `files/voice`, unloads 60 s after the last use. `VoicePreview`: the "Hear" button.
- Setting: Settings → AI voice (`Prefs.changedAiVoice`). Without an installed voice, Gemini's voice is used.

Files on the phone, in the app's `files/voice/` (never in the APK): `front`, `back`, `pre`, `low`, `high`
`.onnx`, `voice.json`, `sample.pcm`, `farewell.pcm`. `voice.json` has the name, the Gemini source voice,
`male`, the target pitch, and the source's usual pitch and spread.

- A different source voice needs its own `sourcePitch` and `sourceSpread`, or the result has the wrong pitch.
- NPU models are prepared for this phone's chip. A new `low`/`high` must be prepared on the phone first.
- Pitch swings are limited to 2.3 semitones (`SPREAD`). 3.5 is livelier but less like the owner.
- Shorter hearing windows cut the delay but made this voice clearly less accurate.
- Copy of the phone's files: `../my-voice/phone/pulse-voice/`. Rebuilding: `../my-voice/phone/README.txt`.
  Speed notes: `../my-voice/phone/OPTIMIZATION.md`.

Logs: `adb logcat -s PulseVoice`.

## Audio output during calls

`call/AudioRoutes.kt` and the Speaker button on the call screen: with Bluetooth connected it opens a list of
Bluetooth devices, earpiece and speaker; without Bluetooth it only toggles the speaker.

## Installing on the phone

`post-fs-data.sh` deletes the installed update at every boot and uses the module's copy. **Every install
has two steps**, or a reboot brings the old version back:

1. `./gradlew :app:assembleRelease`, then `adb install -r` the release APK.
2. Back up the module's `PulseDialer.apk` to `/data/adb/pulse_backup/`, then replace it in
   `/data/adb/modules/pulse_priv/` (root, mode 644) and copy it to `ksu_module_priv/`.

- Compare the SHA-256 of the built APK, the installed one and the module's copy.
- Always sign with the same key; another key can't update the app.
- A new privileged permission must be in the manifest and in `privapp-permissions-pulse.xml`, and both must
  be updated together before a reboot. A mismatch can stop the phone from booting.
- Afterwards check: `CAPTURE_AUDIO_OUTPUT` and `MODIFY_PHONE_STATE` granted, still the default dialer,
  `files/voice` still there, no crash on start.

## Working with the owner

- Use plain, short answers, and say clearly what was not tested.
- Let the owner hear or see a change (samples, screenshots) before it goes on the phone or to GitHub.
- Screenshots use made-up names, numbers and conversations, from an emulator, never the phone.
