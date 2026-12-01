# Changelog

All notable changes to Sovervox are recorded here. Versions are pre-1.0; `versionCode` increases monotonically.

## 0.9.2 — Unreleased

### Changed
- Screen context is now fully automatic while the phone is unlocked — the include/exclude chip is gone. The only status shown is a passive line for protected apps, and `FLAG_SECURE` screens now say they are hidden by Android instead of implying they are merely opt-in.
- Screen-question detection understands more phrasings ("what does this say", "look at this", "this page", "this email", …).
- The system prompt tells the model to admit a hidden screen rather than ask for a screenshot or invent contents.

### Fixed
- With always-on wake enabled, updating Sovervox as the selected assistant, reconnecting the assistant service, or reopening the app restores a missing listener. Overlapping recovery requests leave a running microphone alone. A disabled wake word stays off; if Android denies a background start, open Sovervox once rather than changing sensitivity.
- Lock-screen HomeKit/Home Assistant commands now use the actual target: a generic power command for named lights or ordinary switches is sent to their own device service. Thermostats, fans and humidifiers also support routine controls without unlocking. Security devices, indirect routines and unscoped calls still require unlocking.
- Unlock & Continue stops the outgoing voice before resuming once. If you unlock first, the request stays available under Continue; it does not run by itself. Interrupted or already-spoken replies no longer restart through a second voice engine.
- Each wake gets a fresh microphone handoff grace period; a previous voice turn no longer causes the wake listener to reclaim the microphone while a new lock-screen session is opening.
- The popup claimed "screen content is being excluded" on a turn that had just attached it.
- README, install, data-flow, credits, security and contributing sections now match 0.9.1 behaviour.

## 0.9.1 — 2026-11-29

### Changed
- App, package path, and all branding renamed from Voxa to Sovervox (`app.voxa.assistant` → `app.sovervox.assistant`).
- Local private notes are stored encrypted (Keystore) instead of as a plaintext JSON file; existing notes migrate on first read.
- CalDAV `DAV:href` responses are verified same-origin (with port defaults), so a hostile server cannot exfiltrate the `Authorization` header.
- Landing/trampoline capture ordering fixed: the overlay is shown before the trampoline task is removed, keeping the assistant UID foreground so Android 17 hands over `SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT` and `SHOW_WITH_SCREENSHOT`.
- DeepSeek models are treated as vision-capable.

## 0.9.0 — 2026-11-28

### Added
- First public-ready release: GPL-3.0-only license, README, release hardening pass.
- Android 17 screen-capture path (`AssistStructure` + screenshot) behind the assistant role.

### Security
- `network_security_config` HTTPS-only (cleartext limited to loopback), no redirect following on any API client, `allowBackup="false"`, Keystore AES-256-GCM `SecretStore`, sensitive-app denylist, prompt-injection taint confirmations, `ACTION_DIAL` for emergency numbers.
