# Changelog

All notable changes to Sovervox are recorded here. Versions are pre-1.0; `versionCode` increases monotonically.

## 0.9.7 — 2026-12-27

### Fixed
- Voice turns now finish reliably in a noisy car: steady road noise no longer keeps the microphone open after you stop speaking. Endpointing learns the cabin noise floor continuously, limits energy-only trailing speech to a short grace window, and — when the owner voiceprint is enabled — drops a long segment that is clearly background or another voice. Quiet and owner-confirmed speech are still trusted directly, so long commands are not cut off.
- Finamp requests use its search-and-play path (`MEDIA_PLAY_FROM_SEARCH`) instead of a legacy media controller it cannot carry, and blank playback/resume still uses its media service.
- Media playback requests stay connected until the player actually starts (or its attempt fails), fixing search-and-play apps that resolve tracks asynchronously (such as Nori), releasing controllers/browsers that complete after a timeout or cancellation, and no longer treating a request that falls back to idle/ended/paused as started.

## 0.9.6 — 2026-12-27

### Fixed
- Bluetooth headset and car voice buttons (`ACTION_VOICE_COMMAND` / `ACTION_ASSIST`) now open the floating popup instead of the full app, while keeping any existing "always use Sovervox" choice for those buttons across updates. Sessions started that way speak replies and play the ready chime even when the phone is locked.
- Chime and spoken replies prefer the connected Bluetooth headset/car output, and the wake listener keeps its capture on the phone's built-in microphone so a connected car/headset cannot take over the recorder route (which broke wake detection and A2DP on older car units).
- **`navigate_to` now honors your default maps app.** System default is the default instead of HERE WeGo, legacy configs with the old implicit HERE WeGo default migrate to System default once, selecting maps in Settings is remembered from then on, and Google Maps gets its turn-by-turn `google.navigation:` intent. The tool description and prompt no longer push HERE WeGo. (Thanks to `@jessemcdowell` in #3.)
- **`lookup_contact` now returns postal addresses.** ContactsContract StructuredPostal rows are read whether the provider supplies a formatted address or only component columns (as with DAVx5/Nextcloud), labeled Home/Work/etc., so “Navigate to …’s home” can use the saved address. (Thanks to `@jessemcdowell` in #4.)

## 0.9.5 — 2026-12-07

### Fixed
- **Voice confirmation no longer approves negated refusals.** Declines are now checked before approvals, action verbs (`send`, `call`) are removed from the approve pattern, and dropped-apostrophe STT forms (`dont`) are handled — so *"no, don't send it"* or *"don't call her"* declines instead of confirming. (Thanks to `@jordanurbs` in PR #2.)
- **Local LAN and Tailscale HTTP servers can now connect.** Previously `network_security_config.xml` blocked cleartext HTTP to private LAN/Tailscale IPs (e.g., OlliteRT, Ollama, llama.cpp on `192.168.x.x`). `LocalCleartextPolicy` now allows HTTP strictly to loopback, RFC 1918 LAN (`10/8`, `172.16/12`, `192.168/16`), Tailscale CGNAT (`100.64/10`), and IPv6 ULA/link-local addresses verified against the resolved peer IP, while keeping all public traffic HTTPS-only. (Thanks to `@bi4key` in Issue #1.)
- **Pasting a full OpenAI endpoint URL works cleanly.** Trailing `/chat/completions` and `/models` suffixes are stripped automatically when resolving both chat and model-catalog requests, and connecting to a new server auto-selects the first available chat model if the saved one isn't in its catalog.

### Added
- **Clear saved API key** action in Settings → AI Provider for switching to unauthenticated local servers.

### Security
- Concatenated Home Assistant entry-relay entity names (such as `switch.frontdoor`, `switch.backdoor`, `switch.garagedoor`) now stay behind lock-screen unlock just like `switch.garage_door`, while `..._lights` stays everyday.
- Gated remaining `Log.w`/`Log.i` calls that can carry provider error bodies or voiceprint scores behind `BuildConfig.DEBUG`.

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
