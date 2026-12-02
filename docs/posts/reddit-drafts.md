# r/GrapheneOS

## Titles (pick one)

1. I vibe-coded a private Siri replacement for GrapheneOS — on-device wake word, your own LLM, no Google (GPL)
2. Made myself a voice assistant for GrapheneOS because I missed Siri and didn't want Google's; sharing it

## Body

I switched from iOS to GrapheneOS and the thing I missed most was just… talking to my phone. "Set a timer", "turn the kitchen light off", "what's on my calendar". Google's assistant was the obvious answer and the obvious privacy cost. So I built my own, for me, and it turned out far better than I expected — good enough that I think other people here might want it.

Full disclosure up front: **this is a vibe-coded project.** I directed and tested it, the code was largely written by AI, and I'm not a professional Android developer. Within that limit I tried to be careful about security and privacy rather than hand-waving it, and the result is something I actually use every day. But it has not been audited, and you should treat it accordingly.

**What it does**

- Wake word ("Hey Vox") and speech recognition run **on-device**, with an optional on-device voiceprint so it only reacts to your voice.
- It holds the Android assistant role, so your normal assistant gesture opens it — no Google app in the loop.
- Spoken replies via local TTS, or just text.
- It can act: Home Assistant (including from the lock screen for non-sensitive devices), tasks, notes, timers, alarms, media, maps, and confirmed calls/messages.
- The brain is any OpenAI-compatible endpoint — a local model on your own box, or a private paid provider.

**Privacy and security, concretely**

- No telemetry, no analytics SDK, no Google dependencies; the APK is stripped so there are no dependency blobs.
- API key stored in the Android Keystore, not plaintext.
- Screen reading is opt-in and can now be switched off entirely; a sensitive-app denylist keeps banking-style apps out of what's sent.
- Local notes are Keystore-encrypted; CalDAV `DAV:href` is same-origin checked.
- Releases are signed with a pinned certificate and published with SHA-256 checksums; dependencies are hash-pinned; the F-Droid recipe pins them and builds the bundled phonetic data from source.
- Latest release fixes a real bug reported here in spirit: the wake listener used to grab the microphone back from other apps, which cut off FUTO keyboard dictation after two or three words.

**What's rough**

Single ABI (arm64 only), ~45 MB, Android 14+. Local STT/TTS models are optional downloads of a few hundred MB each. Some integrations are fiddly to set up (Home Assistant, CalDAV, Joplin). Pre-1.0, so expect rough edges; the changelog is honest about them.

**F-Droid**

I submitted it to F-Droid. The scanner findings are resolved and the recipe is clean, but it's three days old and F-Droid wants three months of history unless the app has users — so it's sitting in review, not available there yet. For now: releases on GitHub, installable by hand or via Obtainium.

**Try it**

https://github.com/JCKGH/Sovervox — GPL-3.0. Releases have the APK and the checksum. Issues and "this broke on my device" reports are genuinely welcome.

And the honest ask: if someone here is a better Android dev than me and wants to fork it or take it over, I'd be glad. The point was never ownership, it was having the thing exist.

# r/VeniceAI (Venice subreddit)

## Titles

1. I built a private Siri-style voice assistant around my Venice subscription (GPL, on-device wake word)
2. A voice assistant front-end for Venice: wake word, voiceprint, screen context — and nothing leaving the phone until it's text

## Body

I pay for Venice because I want a good model without handing everything to Google. What I actually wanted was a Siri replacement on GrapheneOS — and nothing existing let me use *my* subscription for it without routing the audio through someone else's assistant.

So I built one for myself. Honest framing: **it's vibe-coded** — AI-written under my direction, tested by me daily. I'm not a professional developer, it's pre-1.0, and it hasn't been audited. Within that, I tried hard to keep the privacy story real rather than decorative, and I'm proud of how it came out.

**How Venice fits**

Sovervox is the assistant shell: on-device wake word, on-device voiceprint (only your voice wakes it), on-device speech recognition and TTS. Nothing but text ever reaches the network. The text goes to whatever OpenAI-compatible endpoint you configure — in my case Venice, set as `https://api.venice.ai/api/v1` with my own key, using a fast model for voice and a vision model for screenshots. A reasoning-token toggle keeps voice replies snappy.

**What it does beyond chat**

It holds the Android assistant role (system gesture opens it), can speak replies aloud, read the screen when you ask (switchable off completely, with a sensitive-app denylist), and act: Home Assistant, tasks, notes, timers, media, maps, confirmed calls and texts. Keys live in the Android Keystore; no telemetry; no Google dependencies.

**Caveats, plainly**

Arm64 only, Android 14+, ~45 MB. Local TTS/STT models are optional downloads. Integrations need configuration. Pre-1.0. F-Droid submission is in review but blocked by their three-month-history rule for now.

**Links**

https://github.com/JCKGH/Sovervox — GPL-3.0, releases with signed APKs and SHA-256 checksums.

If you're a stronger developer than me and want to fork or take it over, please do — I built it because I wanted it to exist, not because I wanted to own it. And if you try it, tell me what breaks; the last release exists because a user reported a microphone bug.
