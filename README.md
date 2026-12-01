<p align="center"><img src="docs/icon-512.png" width="128" alt="Sovervox"></p>

# Sovervox

**A private voice assistant for GrapheneOS — built for the stack you already self-host.**

Sovervox takes the Default Digital Assistant role on a de-Googled phone and gives you the assistant Google never will: one that listens for you locally, looks at your screen only when it should, and talks to *your* Nextcloud, *your* Home Assistant, *your* Joplin, and *your* model on *your* server.

No Google Play Services, no Firebase, no analytics, no account, and no server in the middle that belongs to this project.

Designed for GrapheneOS first. It runs on any Android 14+ phone, de-Googled or not.

---

## Why it exists

GrapheneOS closes the door on Google, and the assistant layer is usually the last thing people hand back. The alternatives want your microphone recorded by a vendor, want your whole screen uploaded, or want an account before they will talk to you.

Sovervox fills that gap from the other direction. The privacy-sensitive half — wake word, voice identity, speech recognition, speech synthesis — runs on the phone. The thinking half runs wherever you point it.

**If you self-host, that is the whole point.** Your assistant belongs on your homelab, not on someone's rented compute. Aim Sovervox at a model on your own box over Tailscale or LAN and it turns into a plain-language front end for the services you already run: calendars and tasks over CalDAV and `VTODO`, contacts over CardDAV, notes through Joplin with E2EE intact, devices through Home Assistant, search through SearXNG, playback through Jellyfin and AntennaPod. Nothing here requires Nextcloud, Joplin or Home Assistant — but if you run them, Sovervox is built for you.

<p align="center"><img src="docs/screenshots/01-app.png" width="300" alt="Sovervox"><img src="docs/screenshots/02-overlay.png" width="300" alt="Assistant sheet open over an app"></p>

## What it does

- **Acts like a system assistant.** Corner swipe, long-press power, headset button, lock screen, or a hands-free wake phrase — over whatever you're doing, without switching apps.
- **Keeps your voice local.** On-device wake word with an optional local voiceprint so other voices don't trigger it, on-device speech-to-text and text-to-speech. Audio only leaves the phone if you turn cloud speech on.
- **Reads the screen without being nosy.** While unlocked it knows what's on screen. Password managers, 2FA apps, private messengers and banking apps stay off the wire unless you ask about what's on screen.
- **Respects the lock screen.** You can turn off a named light or adjust a thermostat without unlocking. Calls, texts and protected home actions (locks, security alarms, scenes or scripts) wait for *Unlock & Continue*. Unlocking alone doesn't run them.
- **Distrusts what it reads.** Text from the web, a notification or the screen is treated as untrusted; if it tries to trigger something, you get an Approve/Cancel card with the exact payload.
- **Runs your phone hands-free.** Calls, texts, notification replies, timers, alarms, media, weather, maps, contacts, calendar, reminders, notes, smart home, search.
- **Shows you things.** Ask about what's in front of you — the camera opens inside the sheet and the photo is decoded straight into memory.
- **Leaves nothing behind.** Screen text and screenshots live in RAM for one turn only; keys and notes are encrypted with the hardware Keystore; backups are off.

## Works with your stack

| You run | Sovervox will |
|---|---|
| Nextcloud (CalDAV/CardDAV, Tasks) | Read, create, move and complete events and reminders; resolve contacts |
| Joplin Server (or Nextcloud Notes) | Read and write notes with E2EE left switched on; encrypted local notes too |
| Home Assistant | Find devices and control named lights, ordinary switches, thermostats, fans and humidifiers while locked. [Lock-screen rules](docs/security.md#lock-screen) |
| vLLM, Ollama, llama.cpp, LiteLLM, MLX | Use it as the brain, over Tailscale or LAN |
| SearXNG | Search through it instead of a provider's built-in search |
| AntennaPod, Jellyfin/Finamp, VLC, Musicolet | Drive playback and match podcast subscriptions |

A hosted OpenAI-compatible API works too, including Venice. DAVx5, Proton and EteSync calendar/contact sync are fine as well.

## Install

- **GitHub Releases** — download `Sovervox-<version>-arm64-v8a.apk`, check the published SHA-256, install. The signing certificate fingerprint is pinned in [`docs/verifying-releases.md`](docs/verifying-releases.md).
- **Obtainium** — add this repository as an app source.
- **F-Droid** — submission in progress ([recipe](docs/fdroid/)).
- Android 14+, `arm64-v8a`. No speech models are bundled; download them in Settings.

Then: set Sovervox as Default Digital Assistant, switch on **Use text from screen** and **Use screenshot** on that same settings page, add your endpoint, and download the on-device speech models.

## Privacy

There is no server run by this project. Each turn goes from your phone to the endpoint you chose, carrying only what that turn needs; everything else stays local. What goes where, per data type — including what "local" does *not* cover — is in [`docs/privacy.md`](docs/privacy.md).

## Status

Pre-1.0 and developed in the open. Rough edges exist and config can change between releases; `versionCode` only ever increases. Only the newest release is supported.

## More

[Permissions](docs/permissions.md) · [Security model](docs/security.md) · [Architecture](docs/architecture.md) · [Building](docs/building.md) · [Changelog](CHANGELOG.md) · [Credits](docs/credits.md)

Issues and PRs welcome — see [the bug form](.github/ISSUE_TEMPLATE/bug_report.yml) and run `./gradlew testDebugUnitTest` first. Vulnerabilities: private advisory, per [`SECURITY.md`](SECURITY.md).

## License

**GPL-3.0-only.** See [`LICENSE`](LICENSE).
