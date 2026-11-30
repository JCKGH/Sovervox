# Security model

Sovervox holds a microphone, the screen, your messages and your API keys — so the model here is "assume the content is hostile, and prove identity before acting".

## Lock screen

- Locked turns get their own ephemeral history; the unlocked history is never written while the phone is locked, and the History/Settings tabs hide behind the keyguard.
- Personal tools (calendar, reminders, contacts, notes, incoming messages, calls, SMS, email, app launch, camera) and high-risk Home Assistant domains (`lock`, `cover`, `alarm_control_panel`, `script`, `homeassistant`, `shell_command`) are hard-blocked while locked.
- A blocked request gets an **Unlock & Continue** card that dismisses the keyguard and then finishes the command itself.
- Emergency numbers always go through `ACTION_DIAL` — never an automatic call.

## Prompt injection

Content the app did not author — `web_search` results, notification text, calendar events, on-screen text — is wrapped in explicit untrusted-data boundaries and taints the session. A tainted session cannot fire a mutating or sensitive tool without an on-device Approve/Cancel card.

## Confirmations

Calls, SMS, notification replies and high-risk smart-home actions always stop on a native card naming the exact recipient and payload, with optional hands-free "yes"/"cancel". The card is rendered by the app, not the model.

## Screen context

- Attached automatically only while unlocked, and only as a RAM snapshot for the active turn.
- A denylist (password managers, 2FA apps, Signal/Molly/Session/Element, banking/crypto, system Settings) withholds the screen unless the request itself asks about it.
- `FLAG_SECURE` windows are reported as hidden rather than passed on as blank content.

## At rest

- API keys, tokens, passwords, private notes and voiceprint embeddings sit in `SecretStore`, hardware-backed Android Keystore, AES-256-GCM.
- `allowBackup="false"`, `fullBackupContent="false"`, and cloud/device-transfer exclusion rules — a stolen backup carries no keys.
- `android:memtagMode="async"` on supported ARMv9 devices, 16 KB page-aligned native packaging.

## On the wire

- `network_security_config.xml` forbids cleartext globally; loopback is the only exception.
- No redirect following on any API client, and same-origin verification for CalDAV `href` responses.
- Every build-time and in-app model download is pinned by URL, byte size and SHA-256.

## Reporting

Low-risk ideas: a normal issue. A real vulnerability: a private advisory via **Security → Advisories**. See [`SECURITY.md`](../SECURITY.md) for what to include and what counts as in scope.
