# Security model

Sovervox holds a microphone, the screen, your messages and your API keys — so the model here is "assume the content is hostile, and prove identity before acting".

## Lock screen

- Locked turns get their own ephemeral history; the unlocked history is never written while the phone is locked, and the History/Settings tabs hide behind the keyguard.
- Personal tools (calendar reads, reminders, contacts, notes, incoming messages, calls, SMS, email, app launch and camera) stay behind the keyguard. Optional calendar and reminder writes have a separate setting.
- Home Assistant can change named lights, ordinary switches, thermostats, fans and humidifiers while locked. A generic power request for exact, same-domain devices is narrowed to their own service. Locks, alarms, covers, security relays identifiable by their entity IDs, scenes, scripts, helpers and unscoped or unknown service calls need unlock and confirmation. A target that is blank, empty, malformed, mixed-domain or mismatched with the service is rejected before any request instead of being offered as a no-op after unlocking; a request with no target at all stays behind unlock and asks which device to use.
- Sovervox sees Home Assistant entities, not the wiring or automations behind them. Don't expose a door release or alarm as an ordinary, innocuously named switch/light; expose it as a lock, alarm or protected helper. The app cannot infer hidden downstream effects.
- A blocked request gets an **Unlock & Continue** card. If you unlock the phone independently, even before the assistant finishes interpreting your request, the card offers **Continue** instead. Unlocking by itself does not run a protected command. Tapping the card resumes the request once, and any required approval still applies.
- If the keyguard comes back during a turn that started unlocked, that turn stops at the relock with a neutral locked-only note: it is not queued for replay, no further tool call or model request goes out, and the unlocked history stays hidden. The unlocked transcript is kept intact.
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

- HTTPS is enforced for all public endpoints; `LocalCleartextPolicy` restricts cleartext HTTP strictly to loopback (`127.0.0.1`, `::1`, `localhost`), RFC 1918 private LAN ranges (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), Tailscale CGNAT (`100.64.0.0/10`), and IPv6 ULA/link-local addresses verified against the resolved peer IP.
- No redirect following on any API client, and same-origin verification for CalDAV `href` responses.
- Every build-time and in-app model download is pinned by URL, byte size and SHA-256.

## Reporting

Low-risk ideas: a normal issue. A real vulnerability: a private advisory via **Security → Advisories**. See [`SECURITY.md`](../SECURITY.md) for what to include and what counts as in scope.
