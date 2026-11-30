# What leaves your device

There is no project-run backend. Traffic goes from your phone to whatever endpoint you configured, and nowhere else.

| Data | Destination | When |
|---|---|---|
| Your prompt, recent turns, tool results | Your OpenAI-compatible API | Every turn that isn't handled offline |
| On-screen text and screenshot | Your API, inside that turn | While unlocked; denylisted and `FLAG_SECURE` screens per [`security.md`](security.md) |
| Audio | Your API | Only if cloud speech-to-text is enabled |
| Weather / geocoding query | Open-Meteo, OpenStreetMap Nominatim | Only when you ask for weather or maps |
| Model files | Hugging Face / upstream release URLs | Only when you download a model |

## Stays on the phone

- Wake word, voiceprint, speech recognition and speech synthesis, once the models are downloaded.
- Screen text, screenshots and notification buffers — RAM only, never written to disk.
- Keys, tokens, private notes and voiceprint embeddings — encrypted at rest in the Keystore.
- Chat history, if you opt in, is text-only and locally stored with retention you choose.

## What is *not* true

"Fully local" would be wrong. If you use a hosted model, your prompt and its context leave the phone; if you enable cloud speech, so does audio; if you use a hosted CalDAV/CardDAV provider rather than your own server, that provider sees the calendar traffic. The privacy claim is about *who* sees it: the phone's microphone and screen are handled locally, and everything else goes to a server you picked instead of one that comes with the app.

For a fully self-hosted setup, point Sovervox at your own LLM, your own Nextcloud/CalDAV, your own Home Assistant, and keep local STT/TTS downloaded and cloud speech off.
