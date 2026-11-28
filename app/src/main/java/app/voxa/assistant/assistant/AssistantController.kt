package app.voxa.assistant.assistant

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Base64
import app.voxa.assistant.config.ConfigStore
import app.voxa.assistant.config.SecretStore
import app.voxa.assistant.config.VoxaConfig
import app.voxa.assistant.integrations.HomeAssistantClient
import app.voxa.assistant.integrations.NextcloudCalDavClient
import app.voxa.assistant.integrations.WebAndGeoClient
import app.voxa.assistant.llm.LlmTurnResult
import app.voxa.assistant.llm.OpenAiClient
import app.voxa.assistant.llm.ToolCallRequest
import app.voxa.assistant.llm.ToolDefinitions
import app.voxa.assistant.system.CalendarHelper
import app.voxa.assistant.system.ContactsHelper
import app.voxa.assistant.system.DeviceActions
import app.voxa.assistant.system.MessageBuffer
import app.voxa.assistant.voice.SpeechEngine
import app.voxa.assistant.voice.WakeWordService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

enum class ChatRole { USER, ASSISTANT, TOOL_NOTE, ERROR }

data class ChatItem(
    val id: String = UUID.randomUUID().toString(),
    val role: ChatRole,
    val text: String,
    val attachedScreen: Boolean = false,
)

enum class ConfirmKind { CALL, SMS, REPLY_MESSAGE }

data class PendingConfirmation(
    val id: String = UUID.randomUUID().toString(),
    val kind: ConfirmKind,
    val title: String,
    val subtitle: String,
    val bodyPreview: String? = null,
    val confirmLabel: String,
)

data class ScreenContextSnapshot(
    val packageName: String? = null,
    val screenText: String? = null,
    val screenshot: Bitmap? = null,
) {
    val hasAny: Boolean get() = !screenText.isNullOrBlank() || screenshot != null
}

data class AssistantUiState(
    val messages: List<ChatItem> = emptyList(),
    val busy: Boolean = false,
    val listening: Boolean = false,
    val speaking: Boolean = false,
    val voiceOutputEnabled: Boolean = true,
    val isDeviceLocked: Boolean = false,
    val amplitude: Float = 0f,
    val statusLine: String? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val screenAvailable: Boolean = false,
    val includeScreenOnNextTurn: Boolean = false,
    val screenPackage: String? = null,
)

/**
 * Central assistant runtime shared between the VoiceInteractionSession overlay and MainActivity.
 *
 * Key guarantees:
 * - Zero local LLM fallback: speaks directly to the user's configured OpenAI-compatible API (Venice AI or tailnet LLM).
 * - Mandatory explicit confirmation gate for make_call, send_sms, and reply_to_message (never bypassed by LLM output).
 * - Screen text & screenshot stay in RAM only while the session is open, and are sent ONLY when the user opts in or asks about the screen.
 */
class AssistantController(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val http = OpenAiClient.defaultHttpClient()
    private val llm = OpenAiClient(http)
    private val ha = HomeAssistantClient(http)
    private val nextcloud = NextcloudCalDavClient(http)
    private val webGeo = WebAndGeoClient(http)
    val speech = SpeechEngine(appContext, http)

    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    init {
        refreshVoiceOutputState()
    }

    fun isDeviceLocked(): Boolean {
        val km = appContext.getSystemService(KeyguardManager::class.java)
        return runCatching { km?.isKeyguardLocked == true }.getOrDefault(false)
    }

    /**
     * Refreshes lock state and effective voice-output toggle:
     * - Locked phone: uses Settings' `speakWhenLocked` (OFF by default).
     * - Unlocked phone: remembers the user's last conversation toggle (`speakReplies`).
     */
    fun refreshVoiceOutputState() {
        val cfg = ConfigStore.load(appContext)
        val locked = isDeviceLocked()
        val effectiveSpeak = if (locked) cfg.speakWhenLocked else cfg.speakReplies
        _state.update { it.copy(isDeviceLocked = locked, voiceOutputEnabled = effectiveSpeak) }
    }

    /**
     * Toggles whether replies are spoken aloud right from the conversation bar.
     * When unlocked, persists as the remembered preference; when locked, toggles for the current session only
     * (so locked default stays governed by Settings' `speakWhenLocked`).
     */
    fun toggleVoiceOutput() {
        val locked = isDeviceLocked()
        val next = !_state.value.voiceOutputEnabled
        if (!next) {
            speech.stopSpeaking()
        }
        if (!locked) {
            val cfg = ConfigStore.load(appContext)
            ConfigStore.save(appContext, cfg.copy(speakReplies = next))
        }
        _state.update { it.copy(isDeviceLocked = locked, voiceOutputEnabled = next, speaking = if (!next) false else it.speaking) }
    }

    fun openExternalUrl(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("https://", ignoreCase = true) && !clean.startsWith("http://", ignoreCase = true)) return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(clean))
        runCatching { launchExternal(intent) }
    }

    @Volatile
    private var appLauncher: ((android.content.Intent) -> Unit)? = null

    fun setIntentLauncher(launcher: ((android.content.Intent) -> Unit)?) {
        appLauncher = launcher
    }

    private fun launchExternal(intent: android.content.Intent) {
        val l = appLauncher
        if (l != null) {
            l(intent)
        } else {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
        }
    }

    private val apiHistory = mutableListOf<JSONObject>()
    private var screenSnapshot = ScreenContextSnapshot()
    private var activeJob: Job? = null
    private var pendingGate: CompletableDeferred<Boolean>? = null

    fun setScreenText(text: String?, pkg: String?) {
        val clean = text?.trim()?.take(8_000)?.takeIf { it.isNotEmpty() }
        screenSnapshot = screenSnapshot.copy(screenText = clean, packageName = pkg ?: screenSnapshot.packageName)
        _state.update {
            it.copy(
                screenAvailable = screenSnapshot.hasAny,
                screenPackage = screenSnapshot.packageName,
            )
        }
    }

    fun setScreenshot(bmp: Bitmap?) {
        screenSnapshot = screenSnapshot.copy(screenshot = bmp)
        _state.update {
            it.copy(
                screenAvailable = screenSnapshot.hasAny,
                screenPackage = screenSnapshot.packageName,
            )
        }
    }

    fun clearScreenContext() {
        screenSnapshot = ScreenContextSnapshot()
        _state.update {
            it.copy(
                screenAvailable = false,
                includeScreenOnNextTurn = false,
                screenPackage = null,
            )
        }
    }

    fun toggleIncludeScreen() {
        if (!screenSnapshot.hasAny) return
        _state.update { it.copy(includeScreenOnNextTurn = !it.includeScreenOnNextTurn) }
    }

    fun clearConversation() {
        stopCurrent()
        apiHistory.clear()
        _state.update { it.copy(messages = emptyList(), statusLine = null, pendingConfirmation = null) }
    }

    fun stopCurrent() {
        speech.stopRecording()
        speech.stopSpeaking()
        WakeWordService.resumeAfterTurn()
        pendingGate?.complete(false)
        pendingGate = null
        activeJob?.cancel()
        activeJob = null
        _state.update { it.copy(busy = false, listening = false, speaking = false, amplitude = 0f, statusLine = null, pendingConfirmation = null) }
    }

    fun resolveConfirmation(approved: Boolean) {
        pendingGate?.complete(approved)
        pendingGate = null
        _state.update { it.copy(pendingConfirmation = null) }
    }

    fun startVoiceTurn() {
        if (_state.value.listening) {
            speech.stopRecording()
            return
        }
        stopCurrent()
        if (!speech.hasRecordPermission()) {
            appendItem(ChatRole.ERROR, "Microphone permission is required for voice input. Grant it in Settings.")
            return
        }
        val cfg = ConfigStore.load(appContext)
        val apiKey = SecretStore.read(appContext, ConfigStore.SECRET_LLM_KEY)
        val usingLocalStt = cfg.useLocalStt && speech.local.isLocalSttReady()
        if (!usingLocalStt && cfg.sttBaseUrl.contains("venice.ai", ignoreCase = true) && apiKey.isNullOrBlank()) {
            appendItem(ChatRole.ERROR, "Add your Venice AI API key in Settings, or download the on-device Parakeet STT model.")
            return
        }

        WakeWordService.pauseForActiveTurn()
        _state.update { it.copy(listening = true, busy = true, statusLine = "Listening…") }
        // Preload Parakeet STT while the user is speaking so transcription starts immediately when they finish
        if (usingLocalStt) {
            scope.launch(Dispatchers.IO) { speech.local.prewarmStt() }
        }
        activeJob = scope.launch {
            try {
                val wav = withContext(Dispatchers.IO) {
                    // Brief yield if WakeWordService is releasing AudioRecord
                    if (WakeWordService.running.value) Thread.sleep(120)
                    speech.recordUntilSilence(
                        silenceStopMs = cfg.silenceStopMs,
                    ) { amp ->
                        _state.update { it.copy(amplitude = amp) }
                    }
                }
                _state.update { it.copy(listening = false, amplitude = 0f) }
                if (wav == null) {
                    _state.update { it.copy(busy = false, statusLine = null) }
                    return@launch
                }
                _state.update { it.copy(statusLine = if (usingLocalStt) "Transcribing locally…" else "Transcribing…") }
                val transcript = withContext(Dispatchers.IO) {
                    speech.transcribe(cfg, apiKey, wav)
                }
                transcript.onSuccess { text ->
                    if (text.isBlank()) {
                        _state.update { it.copy(busy = false, statusLine = null) }
                    } else {
                        submitPromptInternal(text, spokenInput = true)
                    }
                }.onFailure { err ->
                    appendItem(ChatRole.ERROR, "Voice transcription failed: ${err.message}")
                    _state.update { it.copy(busy = false, statusLine = null) }
                }
            } finally {
                WakeWordService.resumeAfterTurn()
            }
        }
    }

    fun sendText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        stopCurrent()
        activeJob = scope.launch {
            submitPromptInternal(clean, spokenInput = false)
        }
    }

    private fun speakIfAllowed(cfg: VoxaConfig, apiKey: String?, text: String) {
        if (!_state.value.voiceOutputEnabled) return
        scope.launch(Dispatchers.IO) {
            WakeWordService.pauseForActiveTurn()
            _state.update { it.copy(speaking = true) }
            try {
                speech.speak(cfg, apiKey, text)
            } finally {
                _state.update { it.copy(speaking = false) }
                WakeWordService.resumeAfterTurn()
            }
        }
    }

    private suspend fun submitPromptInternal(userText: String, spokenInput: Boolean) {
        val cfg = ConfigStore.load(appContext)
        val apiKey = SecretStore.read(appContext, ConfigStore.SECRET_LLM_KEY)
        val lockedNow = isDeviceLocked()
        if (lockedNow != _state.value.isDeviceLocked) {
            refreshVoiceOutputState()
        }

        if (cfg.offlineFastPathEnabled) {
            val offline = OfflineFastPath.match(userText)
            if (offline != null) {
                appendItem(ChatRole.USER, userText)
                val outcome = runOfflineAction(offline, cfg)
                appendItem(ChatRole.ASSISTANT, outcome)
                _state.update { it.copy(busy = false, statusLine = null) }
                speakIfAllowed(cfg, apiKey, outcome)
                return
            }
        }

        if (cfg.llmBaseUrl.contains("venice.ai", ignoreCase = true) && apiKey.isNullOrBlank()) {
            appendItem(ChatRole.ERROR, "Set your Venice AI API key in Settings before chatting.")
            _state.update { it.copy(busy = false, statusLine = null) }
            return
        }

        // Prewarm local TTS in parallel while waiting for the API response so speech starts immediately
        if (_state.value.voiceOutputEnabled && cfg.useLocalTts) {
            scope.launch(Dispatchers.IO) { speech.local.prewarmTts(cfg.preferKittenTts) }
        }

        val wantsScreen = !lockedNow && (_state.value.includeScreenOnNextTurn ||
            (screenSnapshot.hasAny && asksAboutScreen(userText)))

        appendItem(ChatRole.USER, userText, attachedScreen = wantsScreen)
        _state.update { it.copy(busy = true, statusLine = "Thinking…", includeScreenOnNextTurn = false) }

        val userMsg = buildUserMessageJson(userText, if (wantsScreen) screenSnapshot else null)
        apiHistory += userMsg

        val modelToUse = if (wantsScreen && screenSnapshot.screenshot != null && cfg.visionModel.isNotBlank()) {
            cfg.visionModel
        } else {
            cfg.llmModel
        }

        val hasHa = cfg.homeAssistantUrl.isNotBlank() && SecretStore.has(appContext, ConfigStore.SECRET_HA_TOKEN)
        val hasNc = cfg.nextcloudUrl.isNotBlank() && cfg.nextcloudUsername.isNotBlank() && SecretStore.has(appContext, ConfigStore.SECRET_NEXTCLOUD_PASS)
        val hasSearx = cfg.searxngUrl.isNotBlank()
        val hasNotif = MessageBuffer.isEnabled(appContext) && !lockedNow

        val tools = ToolDefinitions.all(
            includeHomeAssistant = hasHa,
            includeNextcloud = hasNc,
            includeSearxng = hasSearx,
            includeNotifications = hasNotif,
        )

        var steps = 0
        while (steps < 6) {
            steps++
            val messagesForCall = buildList {
                add(JSONObject().put("role", "system").put("content", buildSystemPrompt(cfg, hasHa, hasNc, lockedNow)))
                addAll(apiHistory.takeLast(24))
            }

            val result = withContext(Dispatchers.IO) {
                llm.chat(
                    baseUrl = cfg.llmBaseUrl,
                    apiKey = apiKey,
                    model = modelToUse,
                    messages = messagesForCall,
                    tools = tools,
                    disableThinking = cfg.disableThinking,
                    enableVeniceWebSearch = cfg.enableVeniceWebSearch && !hasSearx,
                )
            }

            when (result) {
                is LlmTurnResult.Error -> {
                    appendItem(ChatRole.ERROR, result.message)
                    _state.update { it.copy(busy = false, statusLine = null) }
                    return
                }
                is LlmTurnResult.TextReply -> {
                    apiHistory += JSONObject().put("role", "assistant").put("content", result.text)
                    appendItem(ChatRole.ASSISTANT, result.text)
                    _state.update { it.copy(busy = false, statusLine = null) }
                    speakIfAllowed(cfg, apiKey, result.text)
                    return
                }
                is LlmTurnResult.ToolCalls -> {
                    apiHistory += result.rawAssistantMessage
                    for (call in result.calls) {
                        _state.update { it.copy(statusLine = "Running ${call.name.replace('_', ' ')}…") }
                        val toolOutput = executeTool(call, cfg)
                        apiHistory += JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", call.id)
                            .put("name", call.name)
                            .put("content", toolOutput)
                    }
                    _state.update { it.copy(statusLine = "Thinking…") }
                }
            }
        }

        appendItem(ChatRole.ERROR, "Stopped after too many tool steps.")
        _state.update { it.copy(busy = false, statusLine = null) }
    }

    private suspend fun executeTool(call: ToolCallRequest, cfg: VoxaConfig): String {
        val args = call.arguments()
        val locked = isDeviceLocked()
        val lockRestrictedTools = setOf(
            "list_calendar_events",
            "delete_calendar_event",
            "list_reminders",
            "complete_reminder",
            "lookup_contact",
            "make_call",
            "send_sms",
            "list_recent_messages",
            "reply_to_message",
            "open_app",
        )
        if (locked && call.name in lockRestrictedTools) {
            val msg = "Unlock your phone first — Voxa won't access personal calendar, reminders, contacts, messages, or calls while locked."
            appendItem(ChatRole.TOOL_NOTE, msg)
            return "Blocked (phone is locked): $msg"
        }
        return when (call.name) {
            "lookup_contact" -> withContext(Dispatchers.IO) {
                val query = args.optString("query")
                if (!ContactsHelper.hasPermission(appContext)) return@withContext "Error: Contacts permission not granted."
                val matches = ContactsHelper.search(appContext, query)
                if (matches.isEmpty()) return@withContext "No contacts found matching '$query'."
                JSONArray().apply {
                    matches.forEach { c ->
                        put(
                            JSONObject().apply {
                                put("name", c.displayName)
                                put("phones", JSONArray(c.phones.map { "${it.first}: ${it.second}" }))
                                if (c.emails.isNotEmpty()) put("emails", JSONArray(c.emails))
                            },
                        )
                    }
                }.toString()
            }

            "make_call" -> {
                val name = args.optString("recipient_name").trim()
                val rawNum = args.optString("phone_number").trim()
                val (resolvedName, resolvedNumber) = resolvePhoneTarget(name, rawNum)
                    ?: return "Error: Could not find a phone number for '$name'."
                val approved = awaitUserConfirmation(
                    PendingConfirmation(
                        kind = ConfirmKind.CALL,
                        title = "Call $resolvedName?",
                        subtitle = resolvedNumber,
                        confirmLabel = if (cfg.directCallAfterConfirm) "Call Now" else "Open Dialer",
                    ),
                )
                if (!approved) {
                    appendItem(ChatRole.TOOL_NOTE, "Cancelled call to $resolvedName.")
                    return "User cancelled the call."
                }
                val res = DeviceActions.placeCall(appContext, resolvedNumber, direct = cfg.directCallAfterConfirm, launch = ::launchExternal)
                res.fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error placing call: ${it.message}" },
                )
            }

            "send_sms" -> {
                val name = args.optString("recipient_name").trim()
                val rawNum = args.optString("phone_number").trim()
                val msg = args.optString("message").trim()
                if (msg.isEmpty()) return "Error: SMS message cannot be empty."
                val (resolvedName, resolvedNumber) = resolvePhoneTarget(name, rawNum)
                    ?: return "Error: Could not find a phone number for '$name'."
                val approved = awaitUserConfirmation(
                    PendingConfirmation(
                        kind = ConfirmKind.SMS,
                        title = "Text $resolvedName?",
                        subtitle = resolvedNumber,
                        bodyPreview = msg,
                        confirmLabel = if (cfg.directSmsAfterConfirm) "Send SMS" else "Open Draft",
                    ),
                )
                if (!approved) {
                    appendItem(ChatRole.TOOL_NOTE, "Cancelled text to $resolvedName.")
                    return "User cancelled sending the SMS."
                }
                val res = DeviceActions.sendSms(appContext, resolvedNumber, msg, direct = cfg.directSmsAfterConfirm, launch = ::launchExternal)
                res.fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error sending SMS: ${it.message}" },
                )
            }

            "list_calendar_events" -> withContext(Dispatchers.IO) {
                val startIso = args.optString("start_iso")
                val endIso = args.optString("end_iso")
                CalendarHelper.listEvents(appContext, startIso, endIso).fold(
                    onSuccess = { list ->
                        if (list.isEmpty()) "No calendar events in that range."
                        else list.joinToString("\n") { CalendarHelper.formatEvent(it) }
                    },
                    onFailure = { "Error reading calendar: ${it.message}" },
                )
            }

            "add_calendar_event" -> withContext(Dispatchers.IO) {
                CalendarHelper.addEvent(
                    ctx = appContext,
                    title = args.optString("title"),
                    startIso = args.optString("start_iso"),
                    endIso = args.optString("end_iso").takeIf { it.isNotBlank() },
                    allDay = args.optBoolean("all_day", false),
                    location = args.optString("location").takeIf { it.isNotBlank() },
                    description = args.optString("description").takeIf { it.isNotBlank() },
                    calendarName = args.optString("calendar_name").takeIf { it.isNotBlank() },
                    preferredCalendarId = cfg.preferredCalendarId,
                    reminderMinutes = if (args.has("reminder_minutes") && !args.isNull("reminder_minutes")) args.optInt("reminder_minutes") else 15,
                ).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error adding calendar event: ${it.message}" },
                )
            }

            "delete_calendar_event" -> withContext(Dispatchers.IO) {
                val id = if (args.has("event_id") && !args.isNull("event_id")) args.optLong("event_id", -1L).takeIf { it > 0L } else null
                CalendarHelper.deleteEvent(
                    ctx = appContext,
                    eventId = id,
                    titleQuery = args.optString("title").takeIf { it.isNotBlank() },
                    startIso = args.optString("start_iso").takeIf { it.isNotBlank() },
                    endIso = args.optString("end_iso").takeIf { it.isNotBlank() },
                ).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error deleting calendar event: ${it.message}" },
                )
            }

            "set_alarm" -> {
                val res = DeviceActions.setAlarm(
                    appContext,
                    args.optInt("hour", -1),
                    args.optInt("minute", -1),
                    args.optString("label").takeIf { it.isNotBlank() },
                    cfg.preferredClockPackage,
                    launch = ::launchExternal,
                )
                res.fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error setting alarm: ${it.message}" },
                )
            }

            "dismiss_alarm" -> {
                val res = DeviceActions.dismissAlarm(
                    appContext,
                    args.optInt("hour", -1),
                    args.optInt("minute", -1),
                    cfg.preferredClockPackage,
                    launch = ::launchExternal,
                )
                res.fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error dismissing alarm: ${it.message}" },
                )
            }

            "set_timer" -> {
                val res = DeviceActions.setTimer(
                    appContext,
                    args.optInt("seconds", -1),
                    args.optString("label").takeIf { it.isNotBlank() },
                    cfg.preferredClockPackage,
                    launch = ::launchExternal,
                )
                res.fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error setting timer: ${it.message}" },
                )
            }

            "navigate_to" -> {
                val dest = args.optString("destination").trim()
                val mode = args.optString("mode", "driving")
                val place = withContext(Dispatchers.IO) {
                    val loc = DeviceActions.coarseLocation(appContext)
                    webGeo.geocode(cfg.nominatimUrl, dest, loc?.first, loc?.second).getOrNull()
                }
                val res = DeviceActions.openMaps(appContext, dest, place, mode, cfg.preferredMapsPackage, launch = ::launchExternal)
                res.fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error opening maps: ${it.message}" },
                )
            }

            "set_flashlight" -> {
                DeviceActions.setFlashlight(appContext, args.optBoolean("on", false)).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error controlling flashlight: ${it.message}" },
                )
            }

            "open_app" -> {
                DeviceActions.openApp(appContext, args.optString("app_name"), launch = ::launchExternal).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error opening app: ${it.message}" },
                )
            }

            "media_control" -> {
                DeviceActions.mediaControl(appContext, args.optString("action", "play_pause")).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error controlling media: ${it.message}" },
                )
            }

            "list_recent_messages" -> {
                val filter = args.optString("sender_filter").takeIf { it.isNotBlank() }
                val msgs = MessageBuffer.listRecent(filter)
                if (msgs.isEmpty()) "No unread message notifications currently in memory."
                else JSONArray().apply {
                    msgs.forEach { m ->
                        put(
                            JSONObject().apply {
                                put("notification_key", m.key)
                                put("app", m.appName)
                                put("sender", m.sender)
                                put("text", m.text)
                                put("can_reply", m.canReply)
                            },
                        )
                    }
                }.toString()
            }

            "reply_to_message" -> {
                val key = args.optString("notification_key")
                val replyText = args.optString("reply_text").trim()
                val target = MessageBuffer.get(key)
                    ?: return "Error: That message notification is no longer active."
                val approved = awaitUserConfirmation(
                    PendingConfirmation(
                        kind = ConfirmKind.REPLY_MESSAGE,
                        title = "Reply to ${target.sender}?",
                        subtitle = target.appName,
                        bodyPreview = replyText,
                        confirmLabel = "Send Reply",
                    ),
                )
                if (!approved) {
                    appendItem(ChatRole.TOOL_NOTE, "Cancelled reply to ${target.sender}.")
                    return "User cancelled the reply."
                }
                MessageBuffer.sendReply(appContext, key, replyText).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error sending reply: ${it.message}" },
                )
            }

            "list_reminders" -> withContext(Dispatchers.IO) {
                val pass = SecretStore.read(appContext, ConfigStore.SECRET_NEXTCLOUD_PASS)
                    ?: return@withContext "Error: Nextcloud password not configured."
                nextcloud.listOpenTasks(
                    cfg.nextcloudUrl,
                    cfg.nextcloudUsername,
                    pass,
                    args.optString("list_name").takeIf { it.isNotBlank() },
                    cfg.nextcloudDefaultTaskList,
                ).fold(
                    onSuccess = { (list, tasks) ->
                        if (tasks.isEmpty()) "No open reminders in '${list.name}'."
                        else "List '${list.name}':\n" + tasks.take(25).joinToString("\n") { t ->
                            val due = t.due?.let { " (due $it)" }.orEmpty()
                            "- ${t.summary}$due [uid=${t.uid}]"
                        }
                    },
                    onFailure = { "Error reading Nextcloud reminders: ${it.message}" },
                )
            }

            "add_reminder" -> withContext(Dispatchers.IO) {
                val pass = SecretStore.read(appContext, ConfigStore.SECRET_NEXTCLOUD_PASS)
                    ?: return@withContext "Error: Nextcloud password not configured."
                nextcloud.addTask(
                    cfg.nextcloudUrl,
                    cfg.nextcloudUsername,
                    pass,
                    args.optString("title"),
                    args.optString("due_iso").takeIf { it.isNotBlank() },
                    args.optString("notes").takeIf { it.isNotBlank() },
                    args.optString("list_name").takeIf { it.isNotBlank() },
                    cfg.nextcloudDefaultTaskList,
                ).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error adding Nextcloud reminder: ${it.message}" },
                )
            }

            "complete_reminder" -> withContext(Dispatchers.IO) {
                val pass = SecretStore.read(appContext, ConfigStore.SECRET_NEXTCLOUD_PASS)
                    ?: return@withContext "Error: Nextcloud password not configured."
                nextcloud.completeTask(
                    cfg.nextcloudUrl,
                    cfg.nextcloudUsername,
                    pass,
                    args.optString("query"),
                    args.optString("list_name").takeIf { it.isNotBlank() },
                    cfg.nextcloudDefaultTaskList,
                ).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error completing reminder: ${it.message}" },
                )
            }

            "ha_list_entities" -> withContext(Dispatchers.IO) {
                val token = SecretStore.read(appContext, ConfigStore.SECRET_HA_TOKEN)
                    ?: return@withContext "Error: Home Assistant token not configured."
                ha.listEntities(
                    cfg.homeAssistantUrl,
                    token,
                    args.optString("query").takeIf { it.isNotBlank() },
                    args.optString("domain").takeIf { it.isNotBlank() },
                ).fold(
                    onSuccess = { entities ->
                        if (entities.isEmpty()) "No matching Home Assistant entities found."
                        else entities.joinToString("\n") { e ->
                            val extra = if (e.attributesSummary.isNotBlank()) " (${e.attributesSummary})" else ""
                            "${e.entityId} | ${e.friendlyName} = ${e.state}$extra"
                        }
                    },
                    onFailure = { "Error querying Home Assistant: ${it.message}" },
                )
            }

            "ha_call_service" -> withContext(Dispatchers.IO) {
                val token = SecretStore.read(appContext, ConfigStore.SECRET_HA_TOKEN)
                    ?: return@withContext "Error: Home Assistant token not configured."
                ha.callService(
                    cfg.homeAssistantUrl,
                    token,
                    args.optString("domain"),
                    args.optString("service"),
                    args.optString("entity_id").takeIf { it.isNotBlank() },
                    args.optString("data_json").takeIf { it.isNotBlank() },
                ).fold(
                    onSuccess = {
                        appendItem(ChatRole.TOOL_NOTE, it)
                        it
                    },
                    onFailure = { "Error calling Home Assistant service: ${it.message}" },
                )
            }

            "web_search" -> withContext(Dispatchers.IO) {
                webGeo.searchSearxng(cfg.searxngUrl, args.optString("query")).fold(
                    onSuccess = { hits ->
                        if (hits.isEmpty()) "No search results."
                        else hits.joinToString("\n") { "${it.title}: ${it.snippet} (${it.url})" }
                    },
                    onFailure = { "Web search error: ${it.message}" },
                )
            }

            else -> "Error: Unknown tool '${call.name}'."
        }
    }

    private suspend fun resolvePhoneTarget(name: String, rawNumber: String): Pair<String, String>? {
        if (rawNumber.isNotBlank()) {
            return (name.ifBlank { rawNumber }) to rawNumber
        }
        if (name.all { it.isDigit() || it in "+-(). " } && name.count { it.isDigit() } >= 3) {
            return name to name
        }
        return withContext(Dispatchers.IO) {
            val hit = ContactsHelper.search(appContext, name, maxResults = 1).firstOrNull()
            val phone = hit?.phones?.firstOrNull()?.second
            if (hit != null && phone != null) hit.displayName to phone else null
        }
    }

    private suspend fun awaitUserConfirmation(card: PendingConfirmation): Boolean {
        val gate = CompletableDeferred<Boolean>()
        pendingGate = gate
        _state.update { it.copy(pendingConfirmation = card, statusLine = "Waiting for confirmation…") }
        return try {
            gate.await()
        } finally {
            pendingGate = null
            _state.update { it.copy(pendingConfirmation = null) }
        }
    }

    private fun appendItem(role: ChatRole, text: String, attachedScreen: Boolean = false) {
        _state.update { it.copy(messages = it.messages + ChatItem(role = role, text = text, attachedScreen = attachedScreen)) }
    }

    private fun buildSystemPrompt(cfg: VoxaConfig, hasHa: Boolean, hasNc: Boolean, isLocked: Boolean): String {
        val now = ZonedDateTime.now()
        val nowStr = now.format(DateTimeFormatter.ofPattern("EEEE, yyyy-MM-dd HH:mm z"))
        val extra = cfg.systemPromptExtra.trim().takeIf { it.isNotEmpty() }?.let { "\nUser preference: $it" }.orEmpty()
        val lockNote = if (isLocked) {
            "\nPRIVACY: The phone is currently LOCKED. Do not read or reveal calendar events, reminders/tasks, contacts, messages, or place calls/texts until the user unlocks the phone."
        } else {
            ""
        }
        return """
            You are Voxa, a fast, private voice and screen assistant running on GrapheneOS.
            Current local date and time: $nowStr.
            Keep spoken replies concise, natural, and direct (1-3 sentences unless the user asks for detail). Never read out raw IDs or JSON.
            Use tools whenever the user asks to perform an action:
            - Before calling or texting a named person, call lookup_contact first unless a number was provided.
            - make_call, send_sms, and reply_to_message automatically prompt the user with a native confirmation card; call them directly when asked.
            - Use list_calendar_events / add_calendar_event / delete_calendar_event for calendar events (synced via DAVx5).
            - Use set_alarm / dismiss_alarm / set_timer for Google Clock alarms and timers.
            - Use navigate_to to geocode and open HERE WeGo Maps.
            ${if (hasNc) "- Use list_reminders / add_reminder / complete_reminder for Nextcloud reminders (Tasks.org)." else ""}
            ${if (hasHa) "- For smart home control, call ha_list_entities first if you are unsure of the exact entity_id, then ha_call_service." else ""}
            When screen text or a screenshot is attached, use it to answer the user's question about what is on screen.
            $lockNote$extra
        """.trimIndent()
    }

    private fun buildUserMessageJson(userText: String, screen: ScreenContextSnapshot?): JSONObject {
        if (screen == null || !screen.hasAny) {
            return JSONObject().put("role", "user").put("content", userText)
        }
        val parts = JSONArray()
        val textBlock = buildString {
            append(userText)
            screen.packageName?.let { append("\n\n[Active app package: $it]") }
            screen.screenText?.let { append("\n\n[On-screen text:]\n$it") }
        }
        parts.put(JSONObject().put("type", "text").put("text", textBlock))
        screen.screenshot?.let { bmp ->
            val b64 = encodeScreenshotBase64(bmp)
            if (b64 != null) {
                parts.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64")),
                )
            }
        }
        return JSONObject().put("role", "user").put("content", parts)
    }

    private fun encodeScreenshotBase64(bmp: Bitmap): String? = runCatching {
        val maxDim = 1080
        val scale = minOf(1f, maxDim.toFloat() / maxOf(bmp.width, bmp.height).coerceAtLeast(1))
        val target = if (scale < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
        } else {
            bmp
        }
        val out = ByteArrayOutputStream()
        target.compress(Bitmap.CompressFormat.JPEG, 78, out)
        Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    private fun runOfflineAction(action: OfflineAction, cfg: VoxaConfig): String = when (action) {
        is OfflineAction.Flashlight -> DeviceActions.setFlashlight(appContext, action.on)
            .getOrElse { "Could not toggle flashlight: ${it.message}" }
        is OfflineAction.SetTimer -> DeviceActions.setTimer(appContext, action.seconds, action.label, cfg.preferredClockPackage, launch = ::launchExternal)
            .getOrElse { "Could not set timer: ${it.message}" }
        is OfflineAction.SetAlarm -> DeviceActions.setAlarm(appContext, action.hour, action.minute, null, cfg.preferredClockPackage, launch = ::launchExternal)
            .getOrElse { "Could not set alarm: ${it.message}" }
        is OfflineAction.Media -> DeviceActions.mediaControl(appContext, action.command)
            .getOrElse { "Could not control media: ${it.message}" }
    }

    private fun asksAboutScreen(q: String): Boolean {
        val low = q.lowercase()
        val triggers = listOf(
            "on my screen", "on screen", "this screen", "this page", "what am i looking at",
            "what is this", "summarize this", "translate this", "read this", "explain this",
            "screenshot", "what's this", "whats this",
        )
        return triggers.any { it in low }
    }
}
