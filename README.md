# Voxa Assistant

Privacy-first native digital assistant for GrapheneOS and de-Googled Android.

Voxa combines an **API-first AI brain** (Venice AI or any OpenAI-compatible server on your own network) with **on-device voice privacy** (local always-on wake word, local Parakeet STT, and local Kokoro/Kitten TTS via `sherpa-onnx`), native Android phone actions, screen-context Q&A, Home Assistant control, and Nextcloud CalDAV reminders.

## Features

- **Default Digital Assistant & Screen Context**: System `VoiceInteractionService` overlay (corner swipe, long-press power, lock screen). Captures `AssistStructure` text and screenshots in RAM only, attached only when you opt in or ask about your screen.
- **Direct OpenAI-Compatible AI Brain**: Speaks directly to Venice AI (with `disable_thinking` / `strip_thinking_response` and function calling) or any self-hosted OpenAI-compatible endpoint — no weak local LLM fallback.
- **Always-On Local Wake Word**: Foreground service using `sherpa-onnx` open-vocabulary KWS (zipformer 3.3M) gated by Silero VAD with a 1-second pre-roll. Supports any custom wake phrase(s) encoded locally via SentencePiece (`bpe.model`). Audio never leaves your phone while waiting.
- **On-Device Speech (Local STT & TTS)**: Downloadable, SHA-256-verified `Parakeet TDT 0.6B v3` (STT) and `Kokoro v1.0` / `Kitten Nano 0.8` (TTS) models, with automatic fallback to cloud/tailnet OpenAI-compatible STT/TTS or Android TTS.
- **Strict Offline Fast-Path**: Handles unambiguous instant commands (`turn on flashlight`, `set a timer for 5 minutes`, `set an alarm for 7:30 am`, `pause music`) even without network connectivity.
- **Mandatory On-Device Confirmation Cards**: Calls, SMS messages, and notification replies always pause on an explicit Cancel / Confirm card showing the recipient, phone number, and exact text. Emergency numbers always open the dialer (`ACTION_DIAL`).
- **Native Integrations**:
  - **Contacts & Calendars**: Android `ContactsContract` and `CalendarContract` (works seamlessly with DAVx5-synced Nextcloud CardDAV/CalDAV and Google Calendars).
  - **Nextcloud Reminders**: Direct CalDAV `VTODO` (`PROPFIND` / `REPORT` / `PUT`) syncing directly with Tasks.org.
  - **Clock**: Alarms and timers via standard `AlarmClock` intents (Google Clock or default Clock).
  - **Maps**: Privacy-respecting OpenStreetMap Nominatim geocoding opening HERE WeGo (`here.directions://` with `geo:` fallback).
  - **Home Assistant**: Direct REST API over HTTPS (works through Tailscale exit nodes).
  - **Messages**: RAM-only `NotificationListenerService` buffer for reading and replying via Android `RemoteInput`.
  - **Web Search**: Private SearXNG support or Venice web search.
- **Security**: Hardware-backed Android Keystore AES-256-GCM secret storage, `allowBackup="false"`, HTTPS-only `network_security_config` (cleartext only on `127.0.0.1`/`localhost`).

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
