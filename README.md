# Sovervox

**Privacy-first, API-first native voice and screen assistant for GrapheneOS and de-Googled Android.**

Sovervox is a native Android Default Digital Assistant (`VoiceInteractionService`) built for users who want modern multimodal AI and hands-free phone control without Google Play Services, cloud wake-word microphones, or weak on-device toy LLMs.

It pairs **on-device voice privacy** — local wake word, local Owner Voiceprint verification, local speech-to-text, and local text-to-speech via `sherpa-onnx` — with **your choice of OpenAI-compatible API** (Venice AI, or a self-hosted model over Tailscale/LAN such as vLLM, Ollama, llama.cpp, LiteLLM, or MLX) and strict lock-screen isolation.

---

## Highlights

### Native System Overlay & Multimodal Vision
- **Default Digital Assistant (`VoiceInteractionService`)**: Summon Sovervox over any app from the corner swipe gesture, long-press power button, headset trigger, lock screen, or hands-free wake word.
- **Fluid Bottom-Sheet Gesture Handle**: Drag down to dismiss or drag up to expand directly into the full app without losing conversation state.
- **Screen Context (`AssistStructure` + Screenshot)**: Understands what is on your screen when unlocked (including Android 17+ foreground assist & screenshot capture), with a one-tap opt-out chip, automatic `FLAG_SECURE` detection, and a **sensitive-app denylist** (password managers, 2FA authenticators, Signal/Molly/Session/Element, banking/crypto apps, and system Settings are excluded unless you explicitly tap to share). Screen captures stay in RAM only for the active turn.
- **Zero-Task In-Overlay Camera & Gallery Sharing**: Capture a photo right inside the overlay viewfinder (`CameraX`, decoded straight into RAM with zero temp files) or share images directly from galleries and cloud photo apps (e.g., Immich) into Sovervox.

### 100% On-Device Voice Pipeline (`sherpa-onnx`)
- **Always-On Local Wake Word**: Open-vocabulary zipformer keyword spotter gated by **Silero VAD** with a 1-second pre-roll buffer. Audio never leaves the device while waiting for your wake phrase (*"Hey Sovervox"*, *"Hey Sover"*, *"Hey Vox"*, or custom phrases encoded on-device via SentencePiece).
- **Local Owner Voiceprint (`TitaNet-Small`)**: Optional speaker verification (~40 MB) so other voices cannot trigger your wake word. Enrolled voiceprint embeddings are encrypted via Android Keystore.
- **Local Speech-to-Text (`Parakeet TDT 0.6B v3`)**: High-accuracy int8 transducer STT (~670 MB) prewarmed while you speak for near-instant transcription.
- **Local Streaming Text-to-Speech (`Kokoro v1.0` & `Kitten Nano 0.8`)**: Natural multi-speaker neural TTS (~354 MB or fast ~60 MB CPU model) streamed sentence-by-sentence into `AudioTrack`, with automatic **12-minute idle RAM unload** so heavy ONNX models drop out of memory when not in use.
- **Optional Cloud / Self-Hosted Speech Fallback**: Any OpenAI-compatible `/audio/transcriptions` and `/audio/speech` endpoint, with automatic model and voice discovery.

### Security & GrapheneOS Hardening
- **Lock-Screen Isolation & Seamless Unlock-and-Resume**:
  - Separate ephemeral lock-screen vs. unlocked chat/API histories, muted by default while locked; opt-in chat history never records locked turns and hides the History/Settings tabs over the keyguard.
  - Personal tools (calendar read/edit/delete, reminders, contacts, notes, incoming messages, calls, SMS, email, app launch, camera) and high-risk Home Assistant domains (`lock`, `cover`, `alarm_control_panel`, `script`, `homeassistant`, `shell_command`) are hard-blocked on the lock screen.
  - Blocked requests present a one-tap **Unlock & Continue** card that dismisses the keyguard and automatically finishes your command.
- **Prompt-Injection Taint Guard**: External content (`web_search`, incoming message notifications, calendar events, on-screen text) is wrapped in explicit untrusted-data boundaries and taints the session — any subsequent sensitive/mutating tool call requires manual on-device card approval.
- **Mandatory Native Confirmation Cards**: Phone calls, SMS, inline notification replies, high-risk smart-home actions, and tainted tool calls always pause on a native Android Approve / Cancel card showing the exact recipient and payload (with optional hands-free *"yes"* / *"cancel"* voice confirmation). Emergency numbers always force `ACTION_DIAL` and never auto-place calls.
- **Encrypted Storage & Transport**:
  - All API keys, tokens, passwords, local private notes, and voiceprint embeddings are encrypted at rest with hardware-backed **Android Keystore AES-256-GCM** (`SecretStore`).
  - `android:allowBackup="false"`, `android:fullBackupContent="false"`, and full cloud/device-transfer exclusion rules.
  - `android:memtagMode="async"` hardware memory tagging on supported ARMv9 / Pixel devices, 16 KB page-aligned native packaging, and Google Play `dependenciesInfo` signing blocks stripped for reproducible builds.
  - Strict `network_security_config.xml`: HTTPS enforced globally (`cleartextTrafficPermitted="false"`), allowing cleartext only on `127.0.0.1` / `localhost`.
  - Shared `OkHttpClient` instances enforce `followRedirects(false)` and `followSslRedirects(false)` (plus same-origin CalDAV `href` verification) so `Authorization` headers can never leak across redirects or untrusted XML responses.
  - Every build-time and in-app voice model download is pinned by commit/release URL, exact byte size, and **SHA-256** digest.

### Native Phone & Self-Hosted Integrations
- **Contacts & Calendars (`ContactsContract` / `CalendarContract`)**: Unicode accent-folded (`Cafe` → `Café`) and phonetic/fuzzy contact resolution (asking before dialing ambiguous matches), plus full calendar list/create/reschedule/delete compatible with **DAVx5** (Nextcloud CardDAV/CalDAV, Proton/EteSync, etc.).
- **Notes (with Native Joplin E2EE)**:
  - **Joplin Server REST API** with pure-Kotlin **JED01 / StringV1 AES-256-GCM + PBKDF2-SHA512** End-to-End Encryption — reads and writes encrypted notes directly without disabling E2EE.
  - Also supports **Joplin Android App** share, **Nextcloud Notes API**, and **Keystore-Encrypted On-Device Private Notes**.
- **Reminders & Tasks (CalDAV `VTODO`)**: Direct `PROPFIND` / `REPORT` / `PUT` client for Nextcloud Tasks and CalDAV servers — syncs straight to **Tasks.org** via DAVx5.
- **Smart Home (Home Assistant)**: Direct REST API entity discovery and service control over HTTPS / Tailscale.
- **Music & Podcasts (`Media3`)**: Background playback control via `MediaBrowser` / `MediaController` and `MEDIA_PLAY_FROM_SEARCH` — including subscribed show matching in **AntennaPod**, **Apple Music**, Jellyfin/Finamp, VLC, Musicolet, and other audio players (usable while locked).
- **Calls & Third-Party Messaging**: Defaults to the system dialer and SMS app; supports explicit app routing (*"text Ana on Signal"*, OpenBubbles, WhatsApp, Telegram, Cheogram) with Android 13+ sensitive-clipboard masking (`EXTRA_IS_SENSITIVE`), plus RAM-only `NotificationListenerService` inline `RemoteInput` replies.
- **Timers, Alarms, Weather, Maps & Search**:
  - Self-hosted exact `AlarmManager.setAlarmClock` countdown timers (survive lock screen, Doze, and reboots) + Clock app alarms.
  - **Open-Meteo** weather forecasts (no API key, no tracking).
  - **OpenStreetMap Nominatim** geocoding + **HERE WeGo** / `geo:` turn-by-turn routing.
  - Self-hosted **SearXNG** web search or provider built-in search.
  - Instant **offline fast-path** for unambiguous local commands (timers, alarms, flashlight, media transport) with zero network round-trip.
- **Opt-In Chat History**: Disabled by default; optional text-only local history with automatic 1/3/7/14/30-day retention pruning and swipe-to-delete.

---

## Quick Setup on GrapheneOS

1. Install the APK and open **Sovervox → Settings**.
2. Tap **Grant Phone Perms** to grant the permissions you want Sovervox to use (Microphone, Contacts, Calendar, Phone/SMS, Camera, Coarse Location, Notifications). If Default Digital Assistant or screen reading is not yet enabled, Sovervox automatically opens Android's **Default Digital Assistant** settings next.
3. Select **Sovervox** as your **Default Digital Assistant**, and turn on **Use text from screen** and **Use screenshot** on that same Android settings page (both default to off on GrapheneOS).
4. Under **AI Provider**, enter your OpenAI-compatible Base URL (defaults to `https://api.venice.ai/api/v1`) and API key, then tap **Test AI Connection & Refresh Models** to populate the Chat, Vision, STT, and TTS model dropdowns.
5. *(Recommended)* Under **On-Device Speech Models**, download **Parakeet TDT 0.6B v3** (local STT) and **Kokoro v1.0** or **Kitten Nano 0.8** (local TTS) so voice recognition and speech synthesis run completely on your phone.
6. *(Optional)* Enable **Always-on wake word** (and **TitaNet-Small** Owner Voiceprint) if you want hands-free wake phrase detection. Set battery usage to **Unrestricted** in **Battery / App Info** for reliable lock-screen wake detection.

---

## Permissions Overview

Sovervox requests permissions strictly for user-invoked features — deny any capability you don't intend to use:

| Permission | Purpose |
|---|---|
| `INTERNET` | Connects to your configured OpenAI-compatible API, optional self-hosted servers (Home Assistant, CalDAV, Joplin, SearXNG), Open-Meteo, OSM Nominatim, and one-time Hugging Face ONNX model downloads. |
| `RECORD_AUDIO` / `FOREGROUND_SERVICE_MICROPHONE` | Voice input and optional always-on local wake-word detection (audio stays on-device unless cloud STT is used). |
| `READ_ASSIST_STRUCTURE_SCREEN_CONTENT` | Install-time permission required on Android 17+ so `AssistStructure` delivers on-screen text to the active Default Digital Assistant when enabled by the user. |
| `READ_CONTACTS` | Local contact lookup (`ContactsContract`) for calls, texts, and email drafts. |
| `CALL_PHONE` / `SEND_SMS` | Placing confirmed calls (`ACTION_CALL`) and confirmed SMS (`SmsManager`); falls back to dialer/SMS drafts if denied or disabled. |
| `READ_CALENDAR` / `WRITE_CALENDAR` | Reading, adding, updating, and deleting calendar events via `CalendarContract`. |
| `CAMERA` | Optional photo attachment ("Look at this") via in-overlay CameraX or system camera. |
| `ACCESS_COARSE_LOCATION` | Optional local weather and nearby map geocoding bias (never fine GPS). |
| `POST_NOTIFICATIONS` / `USE_FULL_SCREEN_INTENT` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Ongoing countdown timers, full-screen timer alarms, and wake-word foreground service indicator. |
| `BIND_NOTIFICATION_LISTENER_SERVICE` *(optional)* | Holds recent unread messaging notifications in RAM only (never written to disk) so you can ask Sovervox to read or reply to them while unlocked. |
| `ACCESS_NOTIFICATION_POLICY` / `MODIFY_AUDIO_SETTINGS` | Toggling Do Not Disturb and adjusting stream volumes on command. |
| `RECEIVE_BOOT_COMPLETED` / `WAKE_LOCK` | Restoring active countdown timers and optional local wake-word service after a reboot. |

---

## Building from Source

### Prerequisites
- **JDK 21**
- **Android SDK** (`compileSdk 37`, `buildToolsVersion 35.0.0`, `minSdk 34` / Android 14+)
- `curl`, `tar`, `bzip2`, `sha256sum`

### 1. Fetch Verified Native Libraries & Voice Assets
Native `sherpa-onnx` binaries (`arm64-v8a`), the open-vocabulary KWS model, Silero VAD, and English `espeak-ng-data` are kept out of Git and fetched reproducibly with pinned SHA-256 verification:

```bash
./tools/fetch_voice_assets.sh
```

### 2. Run Unit Tests & Build APK
```bash
./gradlew --no-daemon testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

For a release build (`minifyEnabled` + R8 resource shrinking), configure your signing key and run `./gradlew --no-daemon assembleRelease`.

> **Linux `aarch64` host note:** Google's Maven-distributed `aapt2` binary is `x86_64`. When building on native ARM64 Linux (e.g., Fedora Asahi), point Gradle at a native `aarch64` `aapt2` binary via `~/.gradle/gradle.properties` or `-Pandroid.aapt2FromMavenOverride=/path/to/aapt2`.

---

## Architecture

```text
app/src/main/java/app/sovervox/assistant/
├── assistant/      AssistantController (turn loop, lock/taint gates), OfflineFastPath
├── config/         ConfigStore (non-secret JSON), SecretStore (Android Keystore AES-256-GCM)
├── integrations/   HomeAssistantClient, NextcloudCalDavClient, NotesClient, JoplinE2ee, WeatherClient, WebAndGeoClient
├── llm/            OpenAiClient (chat completions, tool calls, model catalog), ToolDefinitions
├── security/       SecurityPolicy (lock-screen matrix, prompt-injection taint, sensitive-app denylist)
├── system/         ContactsHelper, CalendarHelper, DeviceActions, MediaLauncher, MessageBuffer, ChatApps, TimerScheduler, ChatHistoryStore
├── ui/             MainActivity, AssistantUi (overlay sheet + chat pane), CameraCaptureLayer, QuickCaptureActivity, TrampolineActivity, MarkdownFormatter
└── voice/          SovervoxVoiceService (VoiceInteractionService/Session), WakeWordService, WakePhraseEncoder, SpeechEngine, LocalSherpaSpeech, SpeakerVerifier, LocalVoiceModels
```

---

## License

**GPL-3.0-only** — see [`LICENSE`](LICENSE).
(`espeak-ng-data` phonetic tables extracted at build time are GPL-3.0; `sherpa-onnx` Kotlin/JNI bindings are Apache-2.0.)
