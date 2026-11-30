# Architecture

```text
app/src/main/java/app/sovervox/assistant/
├── assistant/      AssistantController (turn loop, lock/taint gates), OfflineFastPath
├── config/         ConfigStore (non-secret JSON), SecretStore (Android Keystore AES-256-GCM)
├── integrations/   HomeAssistantClient, NextcloudCalDavClient, NotesClient, JoplinE2ee, WeatherClient, WebAndGeoClient
├── llm/            OpenAiClient (chat completions, tool calls, model catalog), ToolDefinitions
├── security/       SecurityPolicy (lock-screen matrix, prompt-injection taint, sensitive-app denylist)
├── system/         ContactsHelper, CalendarHelper, DeviceActions, MediaLauncher, MessageBuffer, ChatApps, TimerScheduler, ChatHistoryStore
├── ui/             MainActivity, AssistantUi (overlay sheet + chat pane), CameraCaptureLayer, QuickCaptureActivity, TrampolineActivity, MarkdownFormatter
└── voice/          SovervoxVoiceService (VoiceInteractionService/Session), WakeWordService, WakePhraseEncoder, SpeechEngine, LocalSherpaSpeech, SpeakerVerifier, LocalVoiceModels
```

A turn is a straight line: `SovervoxVoiceService` receives the assist callback and screen snapshot, `AssistantController` decides what may be attached (lock state, denylist, taint), `OfflineFastPath` intercepts unambiguous local commands, otherwise `OpenAiClient` sends the turn and streams tool calls back through `ToolDefinitions` into the `system/` and `integrations/` helpers. `SecurityPolicy` gates every mutating step.

Everything is plain Kotlin with Compose; there is no DI framework, no event bus and no database. State is a single `AssistantUiState` flow, persistence is `ConfigStore` plus `SecretStore`, and screen context exists only as an in-memory `ScreenContextSnapshot`.

## Notable implementation choices

- **Capture needs the assistant UID to be foreground**, or Android 17 strips `SHOW_WITH_ASSIST_STRUCTURE_SCREEN_CONTENT` / `SHOW_WITH_SCREENSHOT`. `TrampolineActivity` therefore calls `showOverlayDirect()` *before* `finishAndRemoveTask()`.
- **Screen text is walked with hard limits** (depth 60, 1,500 nodes) so a hostile or huge view tree cannot stall the turn.
- **No redirect following anywhere**: shared `OkHttpClient`s set `followRedirects(false)` and `followSslRedirects(false)`, and CalDAV `DAV:href` replies must resolve same-origin (with 443/80 default ports) so `Authorization` cannot be walked off-host.
- **Timers are owned, not delegated**: `AlarmManager.setAlarmClock` with our own broadcast receiver, so countdowns survive Doze, lock and reboot and cannot be reaped by a third-party clock app.
- **Joplin E2EE is implemented, not bypassed**: JED01/StringV1 with AES-256-GCM + PBKDF2-SHA512 in pure Kotlin, so notes stay encrypted end to end.
