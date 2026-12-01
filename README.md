<p align="center"><img src="docs/icon-512.png" width="128" alt="Sovervox"></p>

# Sovervox

**A private voice assistant for GrapheneOS — built for the stack you already self-host.**

Set Sovervox as the Default Digital Assistant on a de-Googled phone to start a timer, check your calendar or turn off a light in Home Assistant without switching apps.

Sovervox doesn't require Google Play services or a Sovervox account. The app doesn't use Firebase or include analytics.

Designed for GrapheneOS first. It also runs on other arm64 phones with Android 14 or later.

---

## Why it exists

Wake-word detection and the optional voiceprint check run on your phone. When a request needs a language model, it goes to the OpenAI-compatible server you choose.

If you self-host, you can connect to a model on your own server over Tailscale or your LAN. Sovervox works with the calendars and contacts you already sync, encrypted notes in Joplin, devices in Home Assistant, search through SearXNG, and playback through Jellyfin and AntennaPod. Each integration is optional.

<p align="center"><img src="docs/screenshots/01-app.png" width="300" alt="Sovervox"><img src="docs/screenshots/02-overlay.png" width="300" alt="Assistant popup on a plain background, with a sample conversation about cooking pasta"></p>

## What it does

- **Acts like a system assistant.** Corner swipe, long-press power, headset button, lock screen, or a hands-free wake phrase — over whatever you're doing, without switching apps.
- **Voice input and spoken replies.** The wake word and optional voiceprint check run on the phone. Download the speech models for local transcription and spoken replies. If local transcription is off, unavailable or fails, the configured speech server can receive the recording.
- **Screen context.** With screen access enabled, you can ask about the current app while the phone is unlocked. For sensitive apps such as password managers, Sovervox waits until you ask about the screen. Android blocks capture of secure windows.
- **Lock-screen controls.** You can turn off a named light or adjust a thermostat without unlocking. Calls, texts and protected home actions (locks, security alarms, scenes or scripts) wait for *Unlock & Continue*. Unlocking alone doesn't run them.
- **Action confirmations.** Text from the web, a notification or the screen is treated as untrusted. If that content leads to a request to change something, you get an Approve/Cancel card showing the exact action.
- **Runs your phone hands-free.** Calls, texts, notification replies, timers, alarms, media, weather, maps, contacts, calendar, reminders, notes, smart home, search.
- **Camera.** Ask about what's in front of you — the camera opens inside the sheet and the photo is decoded straight into memory.
- **Local storage.** Screen text and screenshots are kept in memory; keys and private notes are encrypted with Android Keystore. App backups are off.

## Works with your stack

| You run | Sovervox will |
|---|---|
| Nextcloud (CalDAV/CardDAV, Tasks) | Read, create, move and complete events and reminders; resolve contacts |
| Joplin Server (or Nextcloud Notes) | Read and write notes with E2EE left switched on; encrypted local notes too |
| Home Assistant | Find devices and control named lights, ordinary switches, thermostats, fans and humidifiers. [Lock-screen controls in 0.9.2](docs/security.md#lock-screen) |
| vLLM, Ollama, llama.cpp, LiteLLM, MLX | Connect to your model over HTTPS on your LAN or through Tailscale |
| SearXNG | Search through it instead of a provider's built-in search |
| AntennaPod, Jellyfin/Finamp, VLC, Musicolet | Drive playback and match podcast subscriptions |

A hosted OpenAI-compatible API works too, including Venice. DAVx5, Proton and EteSync calendar/contact sync are fine as well.

## Install

- **[GitHub Releases](https://github.com/JCKGH/Sovervox-Android/releases/latest)** — download `Sovervox-<version>-arm64-v8a.apk`, check the published SHA-256, then install. The signing certificate fingerprint is in [`docs/verifying-releases.md`](docs/verifying-releases.md).
- **Obtainium** — add `https://github.com/JCKGH/Sovervox-Android` as an app source.
- **F-Droid** — not listed yet. The [draft build recipe](docs/fdroid/) is available for review.
- Android 14+, `arm64-v8a`. Download the optional transcription and voice models in Settings.

Then: set Sovervox as Default Digital Assistant, switch on **Use text from screen** and **Use screenshot** on that same settings page, add your endpoint, and download the on-device speech models.

## Privacy

There is no server run by this project. Your model server receives the prompt and any context included in the request. See [`docs/privacy.md`](docs/privacy.md) for what is shared with speech, weather and other services.

## Status

Pre-1.0. Rough edges exist and config can change between releases; `versionCode` only ever increases. Only the newest release is supported.

## More

[Permissions](docs/permissions.md) · [Security model](docs/security.md) · [Architecture](docs/architecture.md) · [Building](docs/building.md) · [Changelog](CHANGELOG.md) · [Credits](docs/credits.md)

Issues and PRs welcome — see [the bug form](.github/ISSUE_TEMPLATE/bug_report.yml) and run `./gradlew testDebugUnitTest` first. Vulnerabilities: private advisory, per [`SECURITY.md`](SECURITY.md).

## License

**GPL-3.0-only.** See [`LICENSE`](LICENSE).
