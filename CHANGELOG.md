# Changelog

All notable changes to Sovervox are recorded here. Versions are pre-1.0; `versionCode` increases monotonically.

## 0.9.4 — 2026-12-03

### Added
- A short two-note chime when a voice turn starts listening. It plays only once the microphone is genuinely live, and stays quiet on silent, in Do Not Disturb or with the media volume at zero (vibrate still chimes). Settings → Wake word has a switch for it.

### Fixed
- Wake detection at a distance. Three separate near-field assumptions were removed. Silero's wake gate is tuned for near-talk and marked a phrase across the room as non-speech, so the keyword spotter never opened: a slow room-noise gate now starts it on far-field speech too. The listener also ran on `VOICE_RECOGNITION`, whose close-talk noise suppression and AGC strip most of a distant phrase before the spotter sees it, so it now records from the raw mic (and still falls back automatically when Android silences that stream). Finally, a level-gated phrase is lifted by one constant factor derived from the room floor, so the spotter gets near-field-sized amplitudes without per-frame gain pumping.
- The owner voiceprint no longer rejects you for standing further away. Enrolment clips and wake phrases are trimmed to the speech and peak-normalised before the model sees them, so a quiet far-field phrase is scored at the same level as a close-up sample. Existing enrolments benefit without re-recording.
- The trigger trace records the peak level, so a distance miss can be told apart from a level-independent one.

## 0.9.3 — 2026-12-01

### Fixed
- The wake listener no longer takes the microphone back from an app that just started recording. It stays deaf while another recorder (for example the FUTO keyboard's voice typing) is capturing, so dictation is no longer cut off after a few words, and resumes as soon as that app finishes.

### Added
- Screen reading can be switched off completely under Settings → Privacy: no screen text or screenshots are captured or sent until it is switched back on. The redundant "screen reading is on" status line is gone; only a real GrapheneOS capture blocker is still reported.

## 0.9.2 — 2026-11-30

### Fixed
- With always-on wake enabled, updating Sovervox as the selected assistant, reconnecting the assistant service, or reopening the app restores a missing listener. Overlapping recovery requests leave a running microphone alone. A disabled wake word stays off; if Android denies a background start, open Sovervox once rather than changing sensitivity.
- Lock-screen HomeKit/Home Assistant commands now use the actual target: a generic power command for named lights or ordinary switches is sent to their own device service. Thermostats, fans and humidifiers also support routine controls without unlocking. Security devices, indirect routines and unscoped calls still require unlocking.
- Unlock & Continue stops the outgoing voice before resuming once. If you unlock first, the request stays available under Continue; it does not run by itself. Interrupted or already-spoken replies no longer restart through a second voice engine.
- Each wake gets a fresh microphone handoff grace period; a previous voice turn no longer causes the wake listener to reclaim the microphone while a new lock-screen session is opening.


## 0.9.1 — 2026-11-29

### Changed
- App, package path, and all branding renamed from Voxa to Sovervox (`app.voxa.assistant` → `app.sovervox.assistant`).
- Local private notes are stored encrypted (Keystore) instead of as a plaintext JSON file; existing notes migrate on first read.
- CalDAV `DAV:href` responses are verified same-origin (with port defaults), so a hostile server cannot exfiltrate the `Authorization` header.
- Landing/trampoline capture ordering fixed: the overlay is shown before the trampoline task is removed, keeping the assistant UID foreground so Android 17 hands over `SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT` and `SHOW_WITH_SCREENSHOT`.
- DeepSeek models are treated as vision-capable.
- Screen context is attached automatically while unlocked. Protected apps share only on request; Android hides secure windows. The popup no longer labels an attached screen as excluded.

## 0.9.0 — 2026-11-28

### Added
- First public-ready release: GPL-3.0-only license, README, release hardening pass.
- Android 17 screen-capture path (`AssistStructure` + screenshot) behind the assistant role.

### Security
- `network_security_config` HTTPS-only (cleartext limited to loopback), no redirect following on any API client, `allowBackup="false"`, Keystore AES-256-GCM `SecretStore`, sensitive-app denylist, prompt-injection taint confirmations, `ACTION_DIAL` for emergency numbers.
