# Security policy

Sovervox is a personal assistant with microphone, screen-context, SMS/call, and API-key access, so security reports are genuinely useful. There is no bug bounty — just credit in the fix commit if you want it.

## Reporting

- Low-risk / hardening ideas: open a normal issue.
- Actual vulnerability (data leak, prompt-injection escape, auth/redirect flaw, Keystore misuse, lock-screen bypass): open a **private security advisory** on this repository (Security → Advisories → *Report a vulnerability*) instead of a public issue.

Please include: app version and `versionCode`, Android/GrapheneOS build, the provider or integration involved, and either reproduction steps or the exact payload that triggers it. A `logcat` excerpt helps. If the issue is exploitable against a stock install with only the documented setup, say so — that changes the urgency.

## Scope

In scope: `AssistStructure` parsing and screen-context handling, prompt-injection paths that reach tainted tool calls, redirect/auth handling in the HTTP clients, CalDAV `href` trust, `SecretStore` / Keystore usage, lock-screen gating, notification-reply `RemoteInput` handling, and anything that writes secrets or screen text to disk.

Out of scope: the upstream LLM provider's own behaviour, vulnerabilities in the upstream speech models, and anything requiring a rooted device or a malicious app already holding the assistant role.

## Supported versions

Pre-1.0: only the newest release is supported. Fixes land on `main` and ship in the next tagged release.
