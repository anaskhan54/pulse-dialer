# Pulse Dialer

A fast, lean Android dialer with native T9 contact search and in-process call recording.
Built for the Motorola Edge 70 Fusion (Android 17 / SDK 37), minSdk 30, arm64-v8a.

Pulse is installed as a **privileged system app** in `/system/priv-app/PulseDialer`
via a KernelSU post-fs-data overlay, with `CAPTURE_AUDIO_OUTPUT` granted through a
privapp-permissions allowlist. That lets it record calls in-process with
`AudioRecord(VOICE_CALL)` — no root daemon, no socket, no su prompt.

## Screenshots

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/keypad.webp" width="240" alt="Keypad with T9 search"><br>Keypad with T9 search</td>
    <td align="center"><img src="docs/screenshots/recents.webp" width="240" alt="Recents"><br>Recents</td>
    <td align="center"><img src="docs/screenshots/contacts.webp" width="240" alt="Contacts"><br>Contacts</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/incoming.webp" width="240" alt="Incoming call"><br>Incoming call</td>
    <td align="center"><img src="docs/screenshots/in-call.webp" width="240" alt="During a call"><br>During a call</td>
    <td align="center"><img src="docs/screenshots/incoming-popup.webp" width="240" alt="Call pop-up over other apps"><br>Call pop-up over other apps</td>
  </tr>
</table>

### AI call assistant

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/ai-call.webp" width="240" alt="AI talking, with live captions"><br>AI talking, with live captions</td>
    <td align="center"><img src="docs/screenshots/ai-calls.webp" width="240" alt="AI calls with summaries"><br>AI calls with summaries</td>
    <td align="center"><img src="docs/screenshots/ai-conversation.webp" width="240" alt="The whole conversation"><br>The whole conversation</td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/long-press.webp" width="240" alt="Long-press a contact"><br>Long-press a contact</td>
    <td align="center"><img src="docs/screenshots/ai-task.webp" width="240" alt="Tell the AI what to ask"><br>Tell the AI what to ask</td>
  </tr>
</table>

Names, numbers and conversations in the screenshots are made up.

## Features

- **Keypad + T9 search** — type digits on the keypad and Pulse translates them through
  the phone keypad (2=ABC … 9=WXYZ) to match contact names as well as numbers. Exact
  number matches rank first (e.g. `198` → the contact saved with that number at the top), then T9 name prefix /
  word matches, then substring matches.
- **Contacts** — full contact list with photos, type labels, numbers, and live search
  (T9 digits or plain text). Contacts provider observer keeps it in sync.
- **Recents** — full call log with avatars, call type, time and duration; tap to call;
  clear history.
- **In-call screen** — default `InCallService` UI: caller avatar/name/number, live
  call timer, mute, speaker, hold, DTMF keypad, end call, answer/decline, recording
  pill with live timer.
- **Incoming call notifications** — Android 12+ `CallStyle` heads-up notification with
  Answer / Decline while you are in another app (and full-screen incoming UI via
  full-screen intent when the screen is off or locked). Tapping the notification body
  opens the full in-call screen.
- **Stay-in-app answering** — tapping **Answer** on the heads-up keeps the current app
  in the foreground; a foreground-service (type `phoneCall`) ongoing-call notification
  shows the live timer plus **Mute / Speaker / Hang up** controls. Tapping the
  ongoing notification opens the in-call screen. The notification disappears while the
  in-call screen is visible and returns when you leave it mid-call.
- **Missed calls** — if a ringing call ends unanswered (or the caller gives up), a
  missed-call notification with **Call back** is posted; it clears when you open the
  dialer. Declined calls never produce missed notifications.
- **Call waiting** — a second incoming call during an active call plays a repeating
  double-beep in the earpiece (`STREAM_VOICE_CALL`), shows the call-waiting heads-up,
  and answering it holds the first call. The in-call screen shows an
  `On hold · Name · Number  Swap` pill to switch between calls; ending the active call
  automatically resumes a single held call.
- **Call recording** — in-process `AudioRecord` with `MediaRecorder.AudioSource.VOICE_CALL`
  (falling back to `VOICE_COMMUNICATION` / `MIC`). Calls are recorded
  as WAV and turned into AAC (`.m4a`, about 15 times smaller) when they end, saved in the
  app's private files dir (`files/recordings/`), with in-app playback,
  share and delete. Manual Record/Stop button, plus optional auto-record toggle in
  Settings. Recording follows the call, not the screen, so it also works for calls
  answered from the notification. Each file covers one call; swapping calls starts a new one.
- **AI call assistant** — an AI can answer, take over or make a call for you, in Hindi by
  default. See [how it works](#how-the-ai-call-assistant-works).
- **Long-press a contact, search result or recent call** — Call, Call with AI, Copy number.
- **No bloat** — Kotlin + framework Views (no Compose/Material/analytics/trackers),
  release APK ≈ 6 MB.

## Architecture

```
app/src/main/
  cpp/t9_engine.cpp          C++17 JNI T9 engine (native index, single-pass scoring)
  java/com/anas/pulsedialer/
    MainActivity.kt          Keypad, T9 results, Recents, Contacts, Recordings, Settings
    ContactStore.kt          ContactsContract loader (background), dedupe, O(1) lookup
    CallLogStore.kt          CallLog loader / clear
    t9/T9Engine.kt           JNI bridge → libpulse_t9.so
    ui/                      Avatar loader/view, RecyclerView adapters, drawing/format utils
    call/CallManager.kt      Shared call state, multi-call/call-waiting, timer, controls
    call/PulseInCallService.kt  Telecom InCallService (default dialer binding)
    call/InCallActivity.kt   Full-screen in-call UI (showWhenLocked/turnScreenOn)
    call/NotificationController.kt  Incoming/ongoing/missed CallStyle notifications
    call/CallNotificationService.kt phoneCall foreground service for ongoing CallStyle
    call/CallActionReceiver.kt      Notification actions (decline/hangup/mute/speaker)
    call/CallActionActivity.kt      Invisible trampoline for Answer-from-notification
    call/CallRecorder.kt     Decides which call is recorded (auto/manual, call swapping)
    call/ProximityLock.kt    Screen off at the ear during earpiece calls
    call/MissedCallReceiver.kt  Takes over missed-call notifications from Telecom
    call/CallWaitingTone.kt         Earpiece call-waiting double-beep (repeats 10s)
    rec/InProcessRecorder.kt AudioRecord VOICE_CALL → WAV (inside the app process)
    rec/RecordingManager.kt  Recording lifecycle, listing/duration
    rec/RecordingCompressor.kt  WAV → AAC after the call; the WAV goes only once the copy is checked
    agent/CallAgent.kt       AI on a call: start, take over, lost connection, hang up
    agent/AgentSession.kt    Connects call audio to the AI and back
    agent/GeminiLive.kt      Speech-to-speech WebSocket session
    agent/AgentPrompt.kt     Loads what the AI is told; the text itself is not in git
    agent/CallCapture.kt     One capture of the call, shared by recorder and AI
    agent/CallVoice.kt       Plays the AI's voice into the call (Telephony Tx)
    agent/CallMemory.kt      Last 5 minutes of the call, in memory only
    agent/AiCallStore.kt, AiCallActivity.kt  Saved AI calls: summary and conversation
```

## How the AI call assistant works

Uses Gemini Live, a speech-to-speech model, directly from the phone.

| | |
|---|---|
| **AI answer** | On an incoming call: the AI greets the caller and takes a message. |
| **Give to AI** | During a call: continue the conversation, say you're busy, say you'll call back, or type your own instruction. The AI is told what was said in the last 5 minutes. |
| **Call with AI** | Long-press the call button or a contact and type what to ask. |
| **Take over** | The AI stops and your microphone comes back on. |

Live captions show during the call. Afterwards the **AI calls** tab has a summary and the whole
conversation. While the AI talks, your microphone is muted and its voice goes straight into the
call, which needs `MODIFY_PHONE_STATE` from the privapp allowlist. The AI speaks as you.

**Setup:** put your own [Gemini API key](https://aistudio.google.com/apikey) in `local.properties`,
which git ignores, and build:

```properties
gemini.key=YOUR_KEY
```

- Without a key the app builds and works, but without the AI.
- **The key is built into the APK and can be extracted from it. Don't share an APK built with your key.**
- Without `private/assets/agent_prompt.json` (not in git) the AI uses a short default prompt. The
  format is the `DEFAULT` text in `AgentPrompt.kt`.

**Privacy:** call audio goes to Google only when you use the AI, including up to the last 5 minutes
of the call if you tap Give to AI. On Gemini's free tier Google may use it to improve its products.
Check the law on recording and AI calls where you live.

## How privileged recording works

Android only lets privileged callers use `AudioSource.VOICE_CALL`. Pulse gets that
access the same way a stock system dialer does:

- Manifest requests `android.permission.CAPTURE_AUDIO_OUTPUT` (signature|privileged)
  and `android.permission.RECORD_AUDIO` (runtime, granted by the dialer role).
- A KernelSU module (`/data/adb/modules/pulse_priv`) runs `post-fs-data.sh` before
  PackageManager scans system apps. It builds tmpfs mirrors of `/system/priv-app` and
  `/system/etc/permissions`, binds the existing entries back in, then adds
  `/system/priv-app/PulseDialer/PulseDialer.apk` and
  `/system/etc/permissions/privapp-permissions-pulse.xml`. It also shadows
  `/product/priv-app/GoogleDialer` with an empty tmpfs so the stock Google Dialer
  is never scanned by PackageManager. The APK and XML are also copied to
  `/data/pulse_priv_assets/` because KernelSU/Zygisk hides module-path bind mounts
  from app processes.
- The allowlist grants `CAPTURE_AUDIO_OUTPUT` and `MODIFY_PHONE_STATE` to `com.anas.pulsedialer` at boot.
  PackageManager reconciles the existing package record to the system APK (same
  signer/version), keeping data, runtime permissions and the default-dialer role.
- No daemon, socket, token, or `su` prompt is involved. Recording runs inside the
  dialer process and stops when the call ends.

The overlay logic is idempotent and checks entry counts before covering any system
directory; if the overlay fails, the original system dirs stay intact.

**Updating:** `adb install -r` of an APK signed with the same key works until the next
reboot, when `post-fs-data.sh` deletes the `/data/app` update and the module's own copy
is used again. To make an update permanent, also replace `PulseDialer.apk` in
`/data/adb/modules/pulse_priv/` on the device. APKs are not kept in git: copy the
release build to `ksu_module_priv/PulseDialer.apk` before packaging the module.

## Build

```sh
./gradlew :app:assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

Requires Android SDK platform 37, build-tools 36, NDK 28.2 (CMake 3.22.1), JDK 17+.
Release is signed with the local debug keystore.

## Device install (already applied)

- KernelSU module: `/data/adb/modules/pulse_priv/` (module.prop,
  `post-fs-data.sh`, `PulseDialer.apk`, `privapp-permissions-pulse.xml`, `bindrec`).
- System app path: `/system/priv-app/PulseDialer/PulseDialer.apk` (via overlay at boot).
- Permissions: `CAPTURE_AUDIO_OUTPUT` and `MODIFY_PHONE_STATE` via privapp allowlist; runtime permissions
  (contacts, call log, phone, answer calls, notifications, record audio) already granted.
- Default dialer role: `com.anas.pulsedialer`.
- Stock Google Dialer (`com.google.android.dialer`): uninstalled for user 0
  (`pm uninstall --user 0` + `pm uninstall-system-updates`) and hidden at boot by
  the module; Pulse is the only dialer app.

Source for the module is in `ksu_module_priv/`. To (re)install:

```sh
adb push ksu_module_priv /data/local/tmp/pulse_priv
adb shell su -c 'rm -rf /data/adb/modules/pulse_priv && cp -r /data/local/tmp/pulse_priv /data/adb/modules/pulse_priv && rm -rf /data/local/tmp/pulse_priv && chown -R root:root /data/adb/modules/pulse_priv && chmod 755 /data/adb/modules/pulse_priv/post-fs-data.sh /data/adb/modules/pulse_priv/bindrec && chmod 644 /data/adb/modules/pulse_priv/PulseDialer.apk /data/adb/modules/pulse_priv/privapp-permissions-pulse.xml /data/adb/modules/pulse_priv/module.prop && chcon -R u:object_r:system_file:s0 /data/adb/modules/pulse_priv'
adb reboot
```

## Remove

```sh
adb shell su -c 'rm -rf /data/adb/modules/pulse_priv /data/pulse_priv_assets'
adb shell su -c 'cmd role add-role-holder android.app.role.DIALER com.google.android.dialer'
adb reboot
```

Removing the module also stops hiding `/product/priv-app/GoogleDialer`, so the
stock Google Dialer becomes visible again on the next boot.
