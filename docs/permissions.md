# Permissions

Sovervox asks only for capabilities a feature needs, and refuses to fall over when you deny one — the feature just stops being available. Grant from **Settings → Grant Phone Perms**; nothing is requested at first launch.

| Permission | Purpose |
|---|---|
| `INTERNET` | Your configured OpenAI-compatible API, optional self-hosted servers (Home Assistant, CalDAV, Joplin, SearXNG), Open-Meteo, Nominatim, and one-time model downloads. |
| `RECORD_AUDIO` / `FOREGROUND_SERVICE_MICROPHONE` | Voice input and the optional always-on local wake word. Audio stays on-device unless cloud STT is on. |
| `READ_ASSIST_STRUCTURE_SCREEN_CONTENT` | Install-time permission Android 17+ requires before `AssistStructure` will hand screen text to the active Default Digital Assistant. |
| `READ_CONTACTS` | Local contact lookup for calls, texts and email drafts. |
| `CALL_PHONE` / `SEND_SMS` | Confirmed `ACTION_CALL` and `SmsManager` sends; falls back to dialer/SMS drafts when denied. |
| `READ_CALENDAR` / `WRITE_CALENDAR` | Reading, adding, moving and deleting events through `CalendarContract`. |
| `CAMERA` | Optional "look at this" photo capture inside the assistant sheet. |
| `ACCESS_COARSE_LOCATION` | Optional local weather and map bias. Never fine GPS. |
| `POST_NOTIFICATIONS` / `USE_FULL_SCREEN_INTENT` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Timer notifications, full-screen timer alarms, wake-word foreground indicator. |
| `BIND_NOTIFICATION_LISTENER_SERVICE` *(optional)* | Recent unread messages held in RAM only, so you can ask to read or reply while unlocked. |
| `ACCESS_NOTIFICATION_POLICY` / `MODIFY_AUDIO_SETTINGS` | Do Not Disturb and stream volume on command. |
| `RECEIVE_BOOT_COMPLETED` / `WAKE_LOCK` | Restoring active timers and the wake-word service after a reboot. |

Two Android settings live outside the app and are required for screen context: **Default Digital Assistant** (the role itself) and, on that same page, **Use text from screen** and **Use screenshot** — both default to off on GrapheneOS.
