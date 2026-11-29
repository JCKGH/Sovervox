# Sovervox

**Privacy-first, API-first native voice & screen assistant for GrapheneOS and de-Googled Android.**

Sovervox pairs your choice of **OpenAI-compatible LLM** (Venice AI, or a local/self-hosted model on your own network) with **on-device voice privacy** — local always-on wake word, local Owner Voiceprint verification, local Parakeet STT, and local Kokoro/Kitten TTS via `sherpa-onnx` — plus native Android phone actions, smart-home control, encrypted notes, and strict lock-screen security.

## Key Features

- **System Default Digital Assistant & Screen Context**: Native `VoiceInteractionService` bottom-sheet overlay (corner swipe, long-press power button, wake word, or lock screen). Screen text (`AssistStructure`) and screenshots stay in RAM only, are blocked by default on sensitive apps (password managers, banking, 2FA, private messaging), and are sent only when you ask.
- **Direct OpenAI-Compatible AI Brain**: Connects directly to Venice AI (with `disable_thinking` / `strip_thinking_response` and native function calling) or any self-hosted OpenAI-compatible server — no weak local LLM pre-router getting in your way.
- **Always-On Local Wake Word & Owner Voiceprint**:
  - Local `sherpa-onnx` open-vocabulary zipformer KWS gated by Silero VAD. Audio never leaves your phone while waiting.
  - Supports custom wake phrases (default *"Hey Sovervox"*) encoded locally via SentencePiece (`bpe.model`).
  - Optional on-device **Owner Voiceprint** (NVIDIA TitaNet-Small) stored in hardware-backed Android Keystore so other voices don't wake your phone.
- **On-Device Speech (Local STT & TTS)**: Downloadable, SHA-256-verified **Parakeet TDT 0.6B v3** (STT) and **Kokoro v1.0** / **Kitten Nano 0.8** (TTS) with automatic idle RAM release and optional cloud/tailnet STT/TTS fallback.
- **Lock-Screen Privacy & Seamless Unlock-and-Resume**:
  - Separate locked vs. unlocked conversation histories, muted by default when locked.
  - Sensitive personal data (calendar, reminders, contacts, notes, notifications, calls/SMS, screen capture, and Home Assistant locks/covers/alarms) is gated while locked, with a one-tap **Unlock & Continue** banner that picks up right where you left off.
- **Mandatory On-Device Confirmation Cards**: Calls, SMS messages, notification replies, and prompt-injection-tainted actions always pause on an explicit Cancel / Confirm card showing recipient, number, and exact text. Emergency numbers always open the dialer (`ACTION_DIAL`).
- **Native & Self-Hosted Integrations**:
  - **Contacts & Calendars**: Accent-folded & fuzzy contact matching (`ContactsContract`) and full `CalendarContract` CRUD (works with DAVx5-synced Nextcloud CardDAV/CalDAV).
  - **Joplin Notes (with E2EE)**: Direct Joplin Server REST Sync API with pure-Kotlin **JED01 End-to-End Encryption** (AES-256-GCM + PBKDF2-SHA512) for both reading and writing encrypted notes, plus Nextcloud Notes, Joplin App Share, and private local notes options.
  - **Nextcloud Reminders**: Direct CalDAV `VTODO` (`PROPFIND` / `REPORT` / `PUT`) syncing with Tasks.org.
  - **Music & Podcasts**: Background playback via Media3 `MediaController` / `MediaBrowser` (Apple Music, AntennaPod subscription matching, and other audio players).
  - **Home Assistant**: Direct REST API over HTTPS (works seamlessly over Tailscale).
  - **Camera ("Look at this") & Weather**: Native camera capture for multimodal vision questions + Open-Meteo weather.
  - **Clock, Maps & Device Controls**: Alarms/timers (`AlarmClock`), OpenStreetMap Nominatim + HERE WeGo routing, Do Not Disturb, volume, email drafts, and settings panels.
  - **Messages & Web Search**: RAM-only `NotificationListenerService` buffer with `RemoteInput` replies; private SearXNG or Venice web search.
- **Hardened Security**: Hardware-backed Android Keystore AES-256-GCM secret storage, `allowBackup="false"`, zero HTTP redirects on API clients, and HTTPS-only `network_security_config` (cleartext allowed only on `127.0.0.1`/`localhost`).

## Building from Source

1. Download and SHA-256-verify the `sherpa-onnx` native libraries (`arm64-v8a`), wake-word KWS model, Silero VAD, and English `espeak-ng-data`:
   ```bash
   ./tools/fetch_voice_assets.sh
   ```
2. Build and run unit tests (JDK 21 + Android SDK API 36 / build-tools 35.0.0):
   ```bash
   ./gradlew --no-daemon testDebugUnitTest assembleDebug
   ```
   On Linux `aarch64` hosts where Google's bundled `aapt2` is x86-64, pass a native `aarch64` `aapt2` binary via `-Pandroid.aapt2FromMavenOverride=/path/to/aapt2` (or put it in `~/.gradle/gradle.properties`).

## License

GPL-3.0-only (required for `espeak-ng-data` redistribution; `sherpa-onnx` bindings are Apache-2.0).
