package app.sovervox.assistant.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.key
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.sovervox.assistant.SovervoxApp
import app.sovervox.assistant.config.ConfigStore
import app.sovervox.assistant.system.ChatHistoryStore
import app.sovervox.assistant.config.SecretStore
import app.sovervox.assistant.integrations.HomeAssistantClient
import app.sovervox.assistant.integrations.NextcloudCalDavClient
import app.sovervox.assistant.integrations.NotesBackend
import app.sovervox.assistant.integrations.NotesClient
import app.sovervox.assistant.llm.ModelCatalog
import app.sovervox.assistant.llm.OpenAiClient
import app.sovervox.assistant.system.CalendarHelper
import app.sovervox.assistant.system.ChatApps
import app.sovervox.assistant.system.MediaLauncher
import app.sovervox.assistant.system.MessageBuffer
import app.sovervox.assistant.voice.LocalModelManager
import app.sovervox.assistant.voice.LocalSherpaSpeech
import app.sovervox.assistant.voice.LocalVoiceBundle
import app.sovervox.assistant.voice.SovervoxVoiceInteractionService
import app.sovervox.assistant.voice.WakeWordService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_DISMISS_KEYGUARD = "sovervox_dismiss_keyguard"
        const val EXTRA_FORCE_VOICE_OUTPUT = "sovervox_force_voice_output"
        const val EXTRA_ASSIST_FALLBACK = "sovervox_assist_fallback"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launchAction = intent?.action
        // A Bluetooth headset/car voice button resolves to MainActivity (existing users even have
        // an "always" preferred-activity entry pinned to it). Hand off to the popup instead of
        // drawing the full app. AssistTriggerActivity falls back here with EXTRA_ASSIST_FALLBACK
        // only when Sovervox is not bound as the system Default Digital Assistant.
        if ((launchAction == Intent.ACTION_VOICE_COMMAND || launchAction == Intent.ACTION_ASSIST) &&
            intent?.getBooleanExtra(EXTRA_ASSIST_FALLBACK, false) != true
        ) {
            val locked = runCatching {
                getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
            }.getOrDefault(false)
            if (locked) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            }
            runCatching { window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)) }
            runCatching {
                startActivity(
                    Intent(this, AssistTriggerActivity::class.java).apply {
                        action = launchAction
                        addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    },
                )
            }
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            finish()
            return
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        val controller = SovervoxApp.instance.controller
        val startVoice = intent?.action == Intent.ACTION_VOICE_COMMAND || intent?.action == Intent.ACTION_ASSIST
        if (startVoice) {
            // Wake-word fallback path: appear over the keyguard and light the panel like the overlay does.
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            controller.beginVoiceSession(
                forceVoiceOutput = intent?.getBooleanExtra(EXTRA_FORCE_VOICE_OUTPUT, false) == true,
            )
        } else {
            controller.endVoiceSession()
        }
        maybeDismissKeyguard(intent)
        handleIncomingSharedImage(intent)
        maybeShowTimerFired(intent)

        setContent {
            var useDynamicColors by remember { mutableStateOf(ConfigStore.load(this).useDynamicColors) }
            VoxaTheme(useDynamicColors = useDynamicColors) {
                MainShell(
                    controller = controller,
                    autoStartVoice = startVoice,
                    useDynamicColors = useDynamicColors,
                    onDynamicColorsChanged = { useDynamicColors = it },
                )
            }
        }
    }

    /** Opens over the keyguard and raises the system unlock prompt, like other apps do. */
    private fun maybeDismissKeyguard(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_DISMISS_KEYGUARD, false) != true) return
        intent.removeExtra(EXTRA_DISMISS_KEYGUARD)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        if (app.sovervox.assistant.BuildConfig.DEBUG) {
            android.util.Log.d("SovervoxLock", "dismiss-keyguard requested")
        }
        // Post until the window is attached; calling it in onCreate can be a no-op.
        window.decorView.post {
            runCatching {
                getSystemService(android.app.KeyguardManager::class.java)
                    ?.requestDismissKeyguard(this, null)
            }
        }
    }

    private fun maybeShowTimerFired(intent: Intent?) {
        if (intent?.getBooleanExtra(app.sovervox.assistant.system.TimerScheduler.EXTRA_TIMER_FIRED, false) != true) return
        intent.removeExtra(app.sovervox.assistant.system.TimerScheduler.EXTRA_TIMER_FIRED)
        if (app.sovervox.assistant.BuildConfig.DEBUG) {
            android.util.Log.d("SovervoxTimer", "timer fired intent received — showing dialog, finishing=${isFinishing}")
        }
        runCatching {
            android.app.AlertDialog.Builder(this)
                .setTitle("Timer done")
                .setMessage("Your timer has finished.")
                .setPositiveButton("Stop") { _, _ -> app.sovervox.assistant.system.TimerRingService.stop(this) }
                .setOnCancelListener { app.sovervox.assistant.system.TimerRingService.stop(this) }
                .show()
        }.onFailure { android.util.Log.w("SovervoxTimer", "dialog failed: $it") }
    }

    override fun onResume() {
        super.onResume()
        maybeShowTimerFired(intent)
        // Returning to the foreground is a second chance if Android never reconnected the assistant service.
        WakeWordService.ensureListening(this)
        val controller = SovervoxApp.instance.controller
        val action = intent?.action
        if (action != Intent.ACTION_VOICE_COMMAND && action != Intent.ACTION_ASSIST) {
            controller.endVoiceSession()
        } else if (!controller.isDeviceLocked()) {
            // The headset force-speak override only applies while the phone is locked.
            controller.endVoiceSession()
        }
        controller.refreshVoiceOutputState()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        maybeDismissKeyguard(intent)
        handleIncomingSharedImage(intent)
        maybeShowTimerFired(intent)
        if (intent.action == Intent.ACTION_VOICE_COMMAND || intent.action == Intent.ACTION_ASSIST) {
            if (intent.getBooleanExtra(EXTRA_ASSIST_FALLBACK, false) != true) {
                // Already in the app: still show the popup rather than starting a full-screen turn.
                runCatching {
                    startActivity(
                        Intent(this, AssistTriggerActivity::class.java).apply {
                            action = intent.action
                            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
                        },
                    )
                }
                return
            }
            SovervoxApp.instance.controller.beginVoiceSession(
                forceVoiceOutput = intent.getBooleanExtra(EXTRA_FORCE_VOICE_OUTPUT, false),
            )
            SovervoxApp.instance.controller.startVoiceTurn()
        }
    }

    /** Lets users Share any image directly from Immich / gallery / browser into Sovervox! */
    private fun handleIncomingSharedImage(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        if (intent.type?.startsWith("image/") != true) return
        val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: return
        runCatching {
            val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
            var sample = 1
            val longest = maxOf(opts.outWidth, opts.outHeight)
            while (longest / sample > 1600) sample *= 2
            opts.inSampleSize = sample
            opts.inJustDecodeBounds = false
            val bmp = contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, opts)
            }
            if (bmp != null) {
                SovervoxApp.instance.controller.attachCameraPhoto(bmp, label = "Shared image")
            }
        }
    }
}

@Composable
private fun MainShell(
    controller: app.sovervox.assistant.assistant.AssistantController,
    autoStartVoice: Boolean,
    useDynamicColors: Boolean,
    onDynamicColorsChanged: (Boolean) -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val ui by controller.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var startedVoice by remember { mutableStateOf(false) }
    var historyEnabled by remember { mutableStateOf(ConfigStore.load(ctx).keepChatHistory) }
    // Never expose past unlocked chat history or settings while shown over the lock screen!
    val showUnlockedTabs = !ui.isDeviceLocked
    val settingsTab = if (historyEnabled) 2 else 1
    LaunchedEffect(tab, showUnlockedTabs) {
        if (!showUnlockedTabs) {
            tab = 0
            return@LaunchedEffect
        }
        val enabled = ConfigStore.load(ctx).keepChatHistory
        if (enabled != historyEnabled) {
            historyEnabled = enabled
            if (tab > settingsTab) tab = settingsTab
        }
    }
    if (autoStartVoice && !startedVoice) {
        startedVoice = true
        controller.startVoiceTurn()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showUnlockedTabs) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    NavigationBarItem(
                        selected = tab == 0,
                        onClick = { tab = 0 },
                        icon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null) },
                        label = { Text("Assistant") },
                    )
                    if (historyEnabled) {
                        NavigationBarItem(
                            selected = tab == 1,
                            onClick = { tab = 1 },
                            icon = { Icon(Icons.Default.History, contentDescription = null) },
                            label = { Text("History") },
                        )
                    }
                    NavigationBarItem(
                        selected = tab == settingsTab,
                        onClick = { tab = settingsTab },
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                        label = { Text("Settings") },
                    )
                }
            }
        },
    ) { inner ->
        when (if (showUnlockedTabs) tab else 0) {
            0 -> AssistantChatPane(
                controller = controller,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = inner.calculateBottomPadding())
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .imePadding(),
            )
            1 -> if (historyEnabled) {
                HistoryScreen(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = inner.calculateBottomPadding())
                        .statusBarsPadding()
                        .displayCutoutPadding(),
                )
            } else {
                SettingsScreen(
                    useDynamicColors = useDynamicColors,
                    onDynamicColorsChanged = onDynamicColorsChanged,
                    onHistoryChanged = { enabled ->
                        historyEnabled = enabled
                        if (!enabled && tab == 1) tab = 0
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = inner.calculateBottomPadding())
                        .statusBarsPadding()
                        .displayCutoutPadding(),
                )
            }
            2 -> SettingsScreen(
                useDynamicColors = useDynamicColors,
                onDynamicColorsChanged = onDynamicColorsChanged,
                onHistoryChanged = { historyEnabled = it },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = inner.calculateBottomPadding())
                    .statusBarsPadding()
                    .displayCutoutPadding(),
            )
        }
    }
}

@Composable
private fun HistoryScreen(modifier: Modifier = Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var conversations by remember { mutableStateOf(ChatHistoryStore.list(ctx)) }
    var openId by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(refresh) { conversations = ChatHistoryStore.list(ctx) }

    if (openId != null) {
        val conv = conversations.firstOrNull { it.id == openId }
        if (conv == null) {
            openId = null
        } else {
            HistoryDetail(
                conversation = conv,
                modifier = modifier,
                onBack = { openId = null },
                onDelete = {
                    ChatHistoryStore.delete(ctx, conv.id)
                    openId = null
                    refresh++
                },
            )
            return
        }
    }

    Column(modifier = modifier.padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Past chats", style = MaterialTheme.typography.titleLarge)
            Text(
                "${ConfigStore.load(ctx).chatHistoryRetentionDays}-day retention",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (conversations.isEmpty()) {
            Text(
                "Nothing saved yet. Chats appear here as you use the assistant.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 24.dp),
            )
            return
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(conversations, key = { it.id }) { conv ->
                key(conv.id) {
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value != SwipeToDismissBoxValue.Settled) {
                                ChatHistoryStore.delete(ctx, conv.id)
                                conversations = ChatHistoryStore.list(ctx)
                                true
                            } else {
                                false
                            }
                        },
                    )
                    SwipeToDismissBox(
                        state = dismissState,
                        enableDismissFromStartToEnd = true,
                        enableDismissFromEndToStart = true,
                        backgroundContent = {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 4.dp)
                                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.error),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                Icon(
                                    Icons.Default.DeleteOutline,
                                    contentDescription = "Delete chat",
                                    tint = MaterialTheme.colorScheme.onError,
                                    modifier = Modifier.padding(end = 24.dp),
                                )
                            }
                        },
                    ) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth().clickable { openId = conv.id },
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    conv.title.ifBlank { "Chat" },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${conv.messages.size} messages · ${relativeTime(conv.updatedAt)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryDetail(
    conversation: ChatHistoryStore.Conversation,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(
                relativeTime(conversation.updatedAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete chat")
            }
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            reverseLayout = false,
        ) {
            items(conversation.messages) { msg ->
                val mine = msg.role == "user"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
                ) {
                    Surface(
                        color = if (mine) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant,
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(0.88f),
                    ) {
                        Text(
                            msg.text,
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (mine) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

private fun relativeTime(ms: Long): String {
    val diff = System.currentTimeMillis() - ms
    return when {
        diff < 60_000 -> "just now"
        diff < 3_600_000 -> "${diff / 60_000} min ago"
        diff < 86_400_000 -> "${diff / 3_600_000} h ago"
        else -> "${diff / 86_400_000} d ago"
    }
}

@Composable
private fun SettingsScreen(
    useDynamicColors: Boolean,
    onDynamicColorsChanged: (Boolean) -> Unit,
    onHistoryChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cfg by remember { mutableStateOf(ConfigStore.load(ctx)) }
    var llmKeyInput by remember { mutableStateOf("") }
    var haTokenInput by remember { mutableStateOf("") }
    var ncPassInput by remember { mutableStateOf("") }
    var joplinPassInput by remember { mutableStateOf("") }
    var joplinE2eePassInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }
    var llmTestStatus by remember { mutableStateOf<String?>(null) }
    var llmTestOk by remember { mutableStateOf<Boolean?>(null) }
    var haTestStatus by remember { mutableStateOf<String?>(null) }
    var haTestOk by remember { mutableStateOf<Boolean?>(null) }
    var ncTestStatus by remember { mutableStateOf<String?>(null) }
    var ncTestOk by remember { mutableStateOf<Boolean?>(null) }
    var notesTestStatus by remember { mutableStateOf<String?>(null) }
    var notesTestOk by remember { mutableStateOf<Boolean?>(null) }
    var voiceprintStatus by remember { mutableStateOf<String?>(null) }
    var voiceprintEnrolled by remember { mutableStateOf(SovervoxApp.instance.controller.speakerVerifier.isEnrolled()) }
    var downloadLabel by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var modelRefreshTick by remember { mutableIntStateOf(0) }
    var catalog by remember { mutableStateOf<ModelCatalog?>(null) }
    var taskLists by remember { mutableStateOf<List<String>>(emptyList()) }

    val wakeRunning by WakeWordService.running.collectAsState()
    val wakeDetail by WakeWordService.statusDetail.collectAsState()
    val wakeError by WakeWordService.lastError.collectAsState()

    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    val hasLlmKey = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_LLM_KEY) }
    val hasHaToken = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_HA_TOKEN) }
    val hasNcPass = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_NEXTCLOUD_PASS) }
    val hasJoplinPass = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_JOPLIN_PASS) }
    val hasJoplinE2eePass = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_JOPLIN_E2EE_PASS) }
    val isDefaultAssistantBound = remember(resumeTick, statusText) {
        SovervoxVoiceInteractionService.instance != null || runCatching {
            Settings.Secure.getString(ctx.contentResolver, "assistant").orEmpty().contains(ctx.packageName)
        }.getOrDefault(false)
    }
    val assistTextOn = remember(resumeTick, statusText) {
        runCatching { Settings.Secure.getInt(ctx.contentResolver, "assist_structure_enabled", 0) == 1 }.getOrDefault(false)
    }
    val assistShotOn = remember(resumeTick, statusText) {
        runCatching { Settings.Secure.getInt(ctx.contentResolver, "assist_screenshot_enabled", 0) == 1 }.getOrDefault(false)
    }

    val permsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results.count { it.value }
        resumeTick++
        // If Default Digital Assistant or screen-reading switches are still off, guide the user right to them!
        val textOnNow = runCatching { Settings.Secure.getInt(ctx.contentResolver, "assist_structure_enabled", 0) == 1 }.getOrDefault(false)
        val shotOnNow = runCatching { Settings.Secure.getInt(ctx.contentResolver, "assist_screenshot_enabled", 0) == 1 }.getOrDefault(false)
        val boundNow = SovervoxVoiceInteractionService.instance != null || runCatching {
            Settings.Secure.getString(ctx.contentResolver, "assistant").orEmpty().contains(ctx.packageName)
        }.getOrDefault(false)
        if (!boundNow || !textOnNow || !shotOnNow) {
            statusText = "Granted $granted/${results.size} phone permissions — now enable Sovervox + screen reading in Default Digital Assistant settings."
            runCatching { ctx.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }
        } else {
            statusText = "Granted $granted of ${results.size} requested permissions."
        }
    }

    fun persist() {
        ConfigStore.save(ctx, cfg)
        if (llmKeyInput.isNotBlank()) {
            SecretStore.save(ctx, ConfigStore.SECRET_LLM_KEY, llmKeyInput.trim())
            llmKeyInput = ""
        }
        if (haTokenInput.isNotBlank()) {
            SecretStore.save(ctx, ConfigStore.SECRET_HA_TOKEN, haTokenInput.trim())
            haTokenInput = ""
        }
        if (ncPassInput.isNotBlank()) {
            SecretStore.save(ctx, ConfigStore.SECRET_NEXTCLOUD_PASS, ncPassInput.trim())
            ncPassInput = ""
        }
        if (joplinPassInput.isNotBlank()) {
            SecretStore.save(ctx, ConfigStore.SECRET_JOPLIN_PASS, joplinPassInput.trim())
            joplinPassInput = ""
        }
        if (joplinE2eePassInput.isNotBlank()) {
            SecretStore.save(ctx, ConfigStore.SECRET_JOPLIN_E2EE_PASS, joplinE2eePassInput.trim())
            joplinE2eePassInput = ""
        }
        if (cfg.wakeWordEnabled) {
            WakeWordService.start(ctx)
        } else {
            WakeWordService.stop(ctx)
        }
        statusText = "Settings saved securely (Android Keystore)."
    }

    fun refreshCatalog(showStatus: Boolean) {
        scope.launch {
            if (showStatus) {
                llmTestOk = null
                llmTestStatus = "Connecting to AI API & loading available models…"
            }
            val key = SecretStore.read(ctx, ConfigStore.SECRET_LLM_KEY)
            val res = withContext(Dispatchers.IO) {
                OpenAiClient().fetchModelCatalog(cfg.llmBaseUrl, key)
            }
            res.onSuccess { cat ->
                catalog = cat
                var updatedCfg = cfg
                if (cat.chatModels.isNotEmpty() && (updatedCfg.llmModel.isBlank() || updatedCfg.llmModel !in cat.chatModels)) {
                    updatedCfg = updatedCfg.copy(llmModel = cat.chatModels.first())
                }
                if (cat.visionModels.isNotEmpty() && (updatedCfg.visionModel.isBlank() || updatedCfg.visionModel !in cat.visionModels)) {
                    updatedCfg = updatedCfg.copy(visionModel = cat.visionModels.first())
                }
                if (updatedCfg != cfg) {
                    cfg = updatedCfg
                    ConfigStore.save(ctx, updatedCfg)
                }
                if (showStatus) {
                    llmTestOk = true
                    llmTestStatus = "Connected: ${cat.chatModels.size} chat/tool, ${cat.visionModels.size} vision, ${cat.sttModels.size} STT, ${cat.ttsModels.size} TTS models loaded."
                }
            }.onFailure { err ->
                if (showStatus) {
                    llmTestOk = false
                    llmTestStatus = "Connection failed: ${err.message}"
                }
            }
        }
    }

    fun refreshNextcloudTaskLists(showStatus: Boolean) {
        if (cfg.nextcloudUrl.isBlank() || cfg.nextcloudUsername.isBlank()) return
        val pass = SecretStore.read(ctx, ConfigStore.SECRET_NEXTCLOUD_PASS) ?: return
        scope.launch {
            if (showStatus) {
                ncTestOk = null
                ncTestStatus = "Testing Nextcloud CalDAV…"
            }
            val res = withContext(Dispatchers.IO) {
                NextcloudCalDavClient(OpenAiClient.defaultHttpClient()).listTaskLists(cfg.nextcloudUrl, cfg.nextcloudUsername, pass)
            }
            res.onSuccess { lists ->
                taskLists = lists.map { it.name }
                if (showStatus) {
                    ncTestOk = true
                    ncTestStatus = "Connected: found ${lists.size} task list(s): ${lists.joinToString { it.name }}"
                }
            }.onFailure { err ->
                if (showStatus) {
                    ncTestOk = false
                    ncTestStatus = "Nextcloud failed: ${err.message}"
                }
            }
        }
    }

    // Automatically populate dropdowns when entering Settings
    val savedBaseUrl = remember(statusText) { ConfigStore.load(ctx).llmBaseUrl }
    LaunchedEffect(savedBaseUrl, hasLlmKey) {
        if (savedBaseUrl.isNotBlank() && (hasLlmKey || !savedBaseUrl.contains("venice.ai", ignoreCase = true))) {
            refreshCatalog(showStatus = false)
        }
    }
    LaunchedEffect(cfg.nextcloudUrl, cfg.nextcloudUsername, hasNcPass) {
        if (cfg.nextcloudUrl.isNotBlank() && cfg.nextcloudUsername.isNotBlank() && hasNcPass) {
            refreshNextcloudTaskLists(showStatus = false)
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Permissions & GrapheneOS Integration", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    permsLauncher.launch(
                        arrayOf(
                            Manifest.permission.RECORD_AUDIO,
                            Manifest.permission.POST_NOTIFICATIONS,
                            Manifest.permission.READ_CONTACTS,
                            Manifest.permission.CALL_PHONE,
                            Manifest.permission.SEND_SMS,
                            Manifest.permission.READ_CALENDAR,
                            Manifest.permission.WRITE_CALENDAR,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                            Manifest.permission.CAMERA,
                        ),
                    )
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Grant Phone Perms")
            }
            OutlinedButton(
                onClick = { ctx.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) },
                modifier = Modifier.weight(1f),
            ) {
                Text(if (isDefaultAssistantBound) "Default Asst: Active" else "Set Default Asst")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                modifier = Modifier.weight(1f),
            ) {
                val enabled = remember(resumeTick, statusText) { MessageBuffer.isEnabled(ctx) }
                Text(if (enabled) "Msg Reader: On" else "Enable Msg Reader")
            }
            OutlinedButton(
                onClick = {
                    val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                    ctx.startActivity(i)
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Battery / App Info")
            }
        }
        // No "screen reading: ON" line here — the Screen reading toggle below states it. Only surface the
        // GrapheneOS Secure switches when a real capture blocker exists, since the toggle cannot fix those.
        if (!assistTextOn || !assistShotOn) {
            InlineTestBanner(
                text = "Tap 'Set Default Asst' above and turn on 'Use text from screen' and 'Use screenshot' for Sovervox so it can see your screen when unlocked.",
                ok = null,
            )
        }

        HorizontalDivider()
        Text("Appearance", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        ToggleRow("Match system colors (Material You dynamic theme)", useDynamicColors) { enabled ->
            cfg = cfg.copy(useDynamicColors = enabled)
            ConfigStore.save(ctx, cfg)
            onDynamicColorsChanged(enabled)
        }

        HorizontalDivider()
        Text("AI Provider (OpenAI-Compatible API)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.llmBaseUrl,
            onValueChange = { cfg = cfg.copy(llmBaseUrl = it) },
            label = { Text("API Base URL (OpenAI-compatible endpoint)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = llmKeyInput,
            onValueChange = { llmKeyInput = it },
            label = { Text(if (hasLlmKey) "API Key (saved in Keystore — paste to replace)" else "API Key (optional for local servers)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (hasLlmKey) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = {
                        SecretStore.delete(ctx, ConfigStore.SECRET_LLM_KEY)
                        llmKeyInput = ""
                        statusText = "API key cleared."
                    },
                ) { Text("Clear saved API key") }
            }
        }
        OutlinedButton(
            onClick = {
                persist()
                refreshCatalog(showStatus = true)
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Test AI Connection & Refresh Models") }
        llmTestStatus?.let { msg ->
            InlineTestBanner(text = msg, ok = llmTestOk)
        }

        DropdownSelector(
            label = "Chat / Tool Model",
            selectedValue = cfg.llmModel,
            options = catalog?.chatModels.orEmpty().ifEmpty { listOf(cfg.llmModel) },
            onSelect = {
                cfg = cfg.copy(llmModel = it)
                ConfigStore.save(ctx, cfg)
            },
        )
        DropdownSelector(
            label = "Screen Vision Model (Screenshots)",
            selectedValue = cfg.visionModel,
            options = catalog?.visionModels.orEmpty().ifEmpty { listOf(cfg.visionModel) },
            onSelect = {
                cfg = cfg.copy(visionModel = it)
                ConfigStore.save(ctx, cfg)
            },
        )
        ToggleRow("Disable reasoning/thinking tokens (faster voice)", cfg.disableThinking) { cfg = cfg.copy(disableThinking = it) }
        ToggleRow("Enable provider built-in web search (when no SearXNG)", cfg.enableVeniceWebSearch) { cfg = cfg.copy(enableVeniceWebSearch = it) }

        HorizontalDivider()
        Text("Always-On Local Wake Word (On-Device)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        ToggleRow(
            if (wakeRunning) "Always-on wake word ($wakeDetail)" else "Always-on wake word (Off)",
            cfg.wakeWordEnabled,
        ) { enabled ->
            cfg = cfg.copy(wakeWordEnabled = enabled)
            ConfigStore.save(ctx, cfg)
            if (enabled) WakeWordService.start(ctx) else WakeWordService.stop(ctx)
        }
        wakeError?.let { err ->
            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (!isDefaultAssistantBound) {
            Text(
                "Important: tap 'Set Default Asst' above and pick Sovervox so the wake word can open the bottom sheet over any app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        val knownWakePhrases = listOf("Hey Vox", "Hey Sover", "Hey Sovervox")
        // Keep a previously saved custom phrase visible/selected instead of silently rewriting it.
        val wakePhraseOptions = knownWakePhrases.toMutableList().apply {
            if (cfg.wakePhrase.isNotBlank() && none { it.equals(cfg.wakePhrase.trim(), ignoreCase = true) }) {
                add(0, cfg.wakePhrase.trim())
            }
        }
        DropdownSelector(
            label = "Wake phrase (verified, on-device)",
            selectedValue = cfg.wakePhrase.ifBlank { "Hey Vox" },
            options = wakePhraseOptions,
            onSelect = { chosen ->
                cfg = cfg.copy(wakePhrase = chosen)
                ConfigStore.save(ctx, cfg)
                if (cfg.wakeWordEnabled) WakeWordService.start(ctx)
            },
        )
        val sensitivityOptions = listOf(
            "High (easiest trigger, 0.14)" to 0.14f,
            "Balanced (default, 0.18)" to 0.18f,
            "Strict (fewest false triggers, 0.25)" to 0.25f,
        )
        val currentSensLabel = sensitivityOptions.minByOrNull { kotlin.math.abs(it.second - cfg.wakeSensitivity) }?.first
            ?: "Balanced (default, 0.18)"
        DropdownSelector(
            label = "Wake Word Sensitivity",
            selectedValue = currentSensLabel,
            options = sensitivityOptions.map { it.first },
            onSelect = { chosen ->
                val v = sensitivityOptions.firstOrNull { it.first == chosen }?.second ?: 0.18f
                cfg = cfg.copy(wakeSensitivity = v)
                ConfigStore.save(ctx, cfg)
                if (cfg.wakeWordEnabled) WakeWordService.start(ctx)
            },
        )
        ToggleRow("Play a short chime when it starts listening", cfg.wakeChimeEnabled) {
            cfg = cfg.copy(wakeChimeEnabled = it)
            ConfigStore.save(ctx, cfg)
        }
        val pauseOptions = listOf(
            "Short pause (1.4s)" to 1_400L,
            "Normal pause (2.0s, default)" to 2_000L,
            "Long pause (2.8s — never rushes you)" to 2_800L,
            "Extra long pause (3.5s)" to 3_500L,
        )
        val currentPauseLabel = pauseOptions.minByOrNull { kotlin.math.abs(it.second - cfg.silenceStopMs) }?.first
            ?: "Normal pause (2.0s, default)"
        DropdownSelector(
            label = "Wait Before Answering (Speech Pause)",
            selectedValue = currentPauseLabel,
            options = pauseOptions.map { it.first },
            onSelect = { chosen ->
                val ms = pauseOptions.firstOrNull { it.first == chosen }?.second ?: 2_000L
                cfg = cfg.copy(silenceStopMs = ms)
                ConfigStore.save(ctx, cfg)
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    persist()
                    statusText = "Wake word restarted with phrase '${cfg.wakePhrase}'."
                },
                modifier = Modifier.weight(1f),
            ) { Text("Apply Wake Phrase") }
            OutlinedButton(
                onClick = {
                    val ok = SovervoxVoiceInteractionService.instance?.showOverlay(fromKeyguard = false) == true
                    statusText = if (ok) "Triggered system overlay." else "Sovervox is not active as Default Digital Assistant yet."
                },
                modifier = Modifier.weight(1f),
            ) { Text("Test Overlay") }
        }

        HorizontalDivider()
        Text("On-Device Speech Models (Local STT & TTS)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        ToggleRow("Prefer on-device Parakeet STT when downloaded", cfg.useLocalStt) { cfg = cfg.copy(useLocalStt = it) }
        ToggleRow("Prefer on-device Kokoro/Kitten TTS when downloaded", cfg.useLocalTts) { cfg = cfg.copy(useLocalTts = it) }
        ToggleRow("Use compact Kitten Nano voice (much faster on CPU)", cfg.preferKittenTts) {
            cfg = cfg.copy(preferKittenTts = it, localTtsSpeakerId = if (it) 7 else 3)
            ConfigStore.save(ctx, cfg)
        }

        val localVoices = if (cfg.preferKittenTts) LocalSherpaSpeech.KITTEN_VOICES else LocalSherpaSpeech.KOKORO_VOICES
        val selectedLocalVoice = localVoices.firstOrNull { it.id == cfg.localTtsSpeakerId } ?: localVoices.first()
        DropdownSelector(
            label = if (cfg.preferKittenTts) "Local Voice (Kitten Nano)" else "Local Voice (Kokoro v1.0)",
            selectedValue = selectedLocalVoice.label,
            options = localVoices.map { it.label },
            onSelect = { chosen ->
                val opt = localVoices.firstOrNull { it.label == chosen } ?: return@DropdownSelector
                cfg = cfg.copy(localTtsSpeakerId = opt.id)
                ConfigStore.save(ctx, cfg)
            },
        )
        OutlinedButton(
            onClick = {
                persist()
                statusText = "Testing local voice '${selectedLocalVoice.label}'…"
                scope.launch(Dispatchers.IO) {
                    val res = SovervoxApp.instance.controller.speech.local.speak(
                        text = "Hi, I'm Sovervox. This is how I sound with ${selectedLocalVoice.label.substringBefore('—').trim()}.",
                        speakerId = cfg.localTtsSpeakerId,
                        preferKitten = cfg.preferKittenTts,
                    )
                    withContext(Dispatchers.Main) {
                        statusText = res.fold(
                            onSuccess = { "Voice preview finished." },
                            onFailure = { "Preview failed: ${it.message}" },
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Preview Local Voice") }

        ToggleRow("Offline fast-path (timers, alarms, flashlight, media)", cfg.offlineFastPathEnabled) { cfg = cfg.copy(offlineFastPathEnabled = it) }
        ToggleRow("Keep past chats", cfg.keepChatHistory) {
            cfg = cfg.copy(keepChatHistory = it)
            ConfigStore.save(ctx, cfg)
            onHistoryChanged(it)
            if (it) ChatHistoryStore.prune(ctx)
        }
        if (cfg.keepChatHistory) {
            DropdownSelector(
                label = "Keep past chats for",
                selectedValue = "${cfg.chatHistoryRetentionDays} day${if (cfg.chatHistoryRetentionDays == 1) "" else "s"}",
                options = listOf("1 day", "3 days", "7 days", "14 days", "30 days"),
            ) { chosen ->
                val days = chosen.substringBefore(' ').toIntOrNull() ?: 3
                cfg = cfg.copy(chatHistoryRetentionDays = days)
                ConfigStore.save(ctx, cfg)
                ChatHistoryStore.prune(ctx)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Past chats appear in a History tab in the main app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { ChatHistoryStore.clearAll(ctx) }) { Text("Clear all") }
            }
        }
        ToggleRow("Follow-up conversation mode (auto-listen after speaking)", cfg.followUpConversationMode) {
            cfg = cfg.copy(followUpConversationMode = it)
            ConfigStore.save(ctx, cfg)
        }
        ToggleRow("Hands-free voice confirmation ('Yes' / 'Cancel' for cards)", cfg.voiceConfirmationEnabled) {
            cfg = cfg.copy(voiceConfirmationEnabled = it)
            ConfigStore.save(ctx, cfg)
        }

        HorizontalDivider()
        Text("Privacy, Security & Owner Voiceprint", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        ToggleRow("Screen reading (share screen text & screenshots)", cfg.screenReadingEnabled) {
            cfg = cfg.copy(screenReadingEnabled = it)
            ConfigStore.save(ctx, cfg)
            SovervoxApp.instance.controller.clearScreenContext()
            SovervoxApp.instance.controller.refreshScreenAccessState()
        }
        ToggleRow("Allow adding calendar/reminders while phone is locked", cfg.allowWritesWhenLocked) {
            cfg = cfg.copy(allowWritesWhenLocked = it)
            ConfigStore.save(ctx, cfg)
        }
        ToggleRow("Require owner voiceprint for wake word (TitaNet-Small)", cfg.speakerVerificationEnabled) {
            cfg = cfg.copy(speakerVerificationEnabled = it)
            ConfigStore.save(ctx, cfg)
        }
        Text(
            "Enrol from the distance you normally talk to the phone. Samples and wake phrases are level-normalised, so a close-up enrolment still recognises a far-field wake.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    val verifier = SovervoxApp.instance.controller.speakerVerifier
                    if (!verifier.isModelReady()) {
                        voiceprintStatus = "Download TitaNet-Small below first."
                        return@OutlinedButton
                    }
                    voiceprintStatus = "Listening — say your wake phrase clearly (2-3s)…"
                    scope.launch(Dispatchers.IO) {
                        WakeWordService.pauseForActiveTurn()
                        try {
                            if (WakeWordService.running.value) Thread.sleep(150)
                            val wav = SovervoxApp.instance.controller.speech.recordUntilSilence(maxDurationMs = 4_500L, silenceStopMs = 1_200L)
                            val msg = if (wav == null) {
                                "No audio captured — check mic permission."
                            } else {
                                verifier.enrollFromWav(wav).fold(
                                    onSuccess = { n ->
                                        voiceprintEnrolled = true
                                        "Voiceprint sample #$n saved securely in Keystore (2-3 samples recommended)."
                                    },
                                    onFailure = { "Enrollment failed: ${it.message}" },
                                )
                            }
                            withContext(Dispatchers.Main) { voiceprintStatus = msg }
                        } finally {
                            WakeWordService.resumeAfterTurn()
                        }
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text(if (voiceprintEnrolled) "Add Voice Sample" else "Enroll Voiceprint") }
            if (voiceprintEnrolled) {
                OutlinedButton(
                    onClick = {
                        SovervoxApp.instance.controller.speakerVerifier.clearEnrollment()
                        voiceprintEnrolled = false
                        voiceprintStatus = "Voiceprint cleared."
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Clear Voiceprint") }
            }
        }
        voiceprintStatus?.let { InlineTestBanner(text = it, ok = voiceprintEnrolled) }
        Text(
            "Built-in protections: lock-screen chat isolation, HA lock/alarm/cover gate, prompt-injection taint confirmation, sensitive-app screen denylist, and zero HTTP redirects.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        downloadLabel?.let { dl ->
            Text(dl, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            LinearProgressIndicator(progress = { downloadProgress }, modifier = Modifier.fillMaxWidth())
        }

        LocalVoiceBundle.entries.forEach { bundle ->
            val installed = remember(modelRefreshTick) { LocalModelManager.isInstalled(ctx, bundle) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(bundle.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        if (installed) "Installed & SHA-256 verified (${bundle.sizeSummary})" else "Not downloaded (${bundle.sizeSummary})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (installed) {
                    OutlinedButton(
                        onClick = {
                            LocalModelManager.deleteBundle(ctx, bundle)
                            modelRefreshTick++
                            statusText = "Deleted ${bundle.title}."
                        },
                    ) { Text("Delete") }
                } else {
                    Button(
                        enabled = downloadLabel == null,
                        onClick = {
                            downloadLabel = "Starting ${bundle.title}…"
                            downloadProgress = 0f
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    LocalModelManager.downloadBundle(ctx, OpenAiClient.defaultHttpClient(), bundle) { done, total, msg ->
                                        downloadLabel = msg
                                        downloadProgress = if (total > 0) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                    }
                                }
                                downloadLabel = null
                                modelRefreshTick++
                                statusText = res.fold(
                                    onSuccess = { "${bundle.title} downloaded and verified." },
                                    onFailure = { "Download failed: ${it.message}" },
                                )
                            }
                        },
                    ) { Text("Download") }
                }
            }
        }

        HorizontalDivider()
        Text("Cloud / Tailnet Speech Fallback (STT / TTS)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.sttBaseUrl,
            onValueChange = { cfg = cfg.copy(sttBaseUrl = it) },
            label = { Text("STT Base URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        DropdownSelector(
            label = "Cloud STT Model",
            selectedValue = cfg.sttModel,
            options = catalog?.sttModels.orEmpty().ifEmpty {
                listOf("nvidia/parakeet-tdt-0.6b-v3", "openai/whisper-large-v3", cfg.sttModel).distinct()
            },
            onSelect = {
                cfg = cfg.copy(sttModel = it)
                ConfigStore.save(ctx, cfg)
            },
        )
        OutlinedTextField(
            value = cfg.ttsBaseUrl,
            onValueChange = { cfg = cfg.copy(ttsBaseUrl = it) },
            label = { Text("TTS Base URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        val ttsModelOptions = catalog?.ttsModels.orEmpty().ifEmpty {
            listOf("tts-kokoro", cfg.ttsModel).distinct()
        }
        DropdownSelector(
            label = "Cloud TTS Model",
            selectedValue = cfg.ttsModel,
            options = ttsModelOptions,
            onSelect = { chosen ->
                val voicesForModel = catalog?.ttsVoicesByModel?.get(chosen).orEmpty()
                val nextVoice = if (voicesForModel.isNotEmpty() && cfg.ttsVoice !in voicesForModel) voicesForModel.first() else cfg.ttsVoice
                cfg = cfg.copy(ttsModel = chosen, ttsVoice = nextVoice)
                ConfigStore.save(ctx, cfg)
            },
        )
        val cloudVoiceOptions = catalog?.ttsVoicesByModel?.get(cfg.ttsModel).orEmpty().ifEmpty {
            listOf("af_heart", "af_bella", "af_nova", "af_sky", "am_michael", "am_adam", "bf_emma", "bm_george", cfg.ttsVoice).distinct()
        }
        DropdownSelector(
            label = "Cloud TTS Voice",
            selectedValue = cfg.ttsVoice,
            options = cloudVoiceOptions,
            onSelect = {
                cfg = cfg.copy(ttsVoice = it)
                ConfigStore.save(ctx, cfg)
            },
        )
        ToggleRow("Speak replies aloud when unlocked", cfg.speakReplies) {
            cfg = cfg.copy(speakReplies = it)
            ConfigStore.save(ctx, cfg)
            SovervoxApp.instance.controller.refreshVoiceOutputState()
        }
        ToggleRow("Speak replies aloud when phone is locked (default off)", cfg.speakWhenLocked) {
            cfg = cfg.copy(speakWhenLocked = it)
            ConfigStore.save(ctx, cfg)
            SovervoxApp.instance.controller.refreshVoiceOutputState()
        }

        HorizontalDivider()
        Text("Home Assistant (Smart Home)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.homeAssistantUrl,
            onValueChange = { cfg = cfg.copy(homeAssistantUrl = it) },
            label = { Text("Server URL (e.g. https://homeassistant.example.com)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = haTokenInput,
            onValueChange = { haTokenInput = it },
            label = { Text(if (hasHaToken) "Long-Lived Token (saved — paste to replace)" else "Long-Lived Access Token") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = {
                persist()
                haTestOk = null
                haTestStatus = "Testing Home Assistant…"
                scope.launch {
                    val token = SecretStore.read(ctx, ConfigStore.SECRET_HA_TOKEN).orEmpty()
                    val res = withContext(Dispatchers.IO) {
                        HomeAssistantClient(OpenAiClient.defaultHttpClient()).testConnection(cfg.homeAssistantUrl, token)
                    }
                    res.fold(
                        onSuccess = {
                            haTestOk = true
                            haTestStatus = "Home Assistant OK: $it"
                        },
                        onFailure = {
                            haTestOk = false
                            haTestStatus = "Home Assistant failed: ${it.message}"
                        },
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Test Home Assistant") }
        haTestStatus?.let { msg ->
            InlineTestBanner(text = msg, ok = haTestOk)
        }

        HorizontalDivider()
        Text("Reminders & Tasks (CalDAV VTODO)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.nextcloudUrl,
            onValueChange = { cfg = cfg.copy(nextcloudUrl = it) },
            label = { Text("CalDAV Server URL (e.g. https://cloud.example.com)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.nextcloudUsername,
            onValueChange = { cfg = cfg.copy(nextcloudUsername = it) },
            label = { Text("CalDAV Username") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = ncPassInput,
            onValueChange = { ncPassInput = it },
            label = { Text(if (hasNcPass) "App Password (saved — paste to replace)" else "CalDAV App Password") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        DropdownSelector(
            label = "Default Task List",
            selectedValue = cfg.nextcloudDefaultTaskList.ifBlank { taskLists.firstOrNull() ?: "First available list (tap Test to load)" },
            options = if (taskLists.isNotEmpty()) {
                listOf("First available list") + taskLists
            } else {
                listOf(cfg.nextcloudDefaultTaskList.ifBlank { "First available list" })
            },
            onSelect = { chosen ->
                cfg = cfg.copy(nextcloudDefaultTaskList = if (chosen == "First available list") "" else chosen)
                ConfigStore.save(ctx, cfg)
            },
        )
        OutlinedButton(
            onClick = {
                persist()
                refreshNextcloudTaskLists(showStatus = true)
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Test CalDAV & Refresh Task Lists") }
        ncTestStatus?.let { msg ->
            InlineTestBanner(text = msg, ok = ncTestOk)
        }

        HorizontalDivider()
        Text("Notes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        val selectedNotesBackend = NotesBackend.of(cfg.notesBackend)
        DropdownSelector(
            label = "Notes Backend",
            selectedValue = selectedNotesBackend.label,
            options = NotesBackend.entries.map { it.label },
            onSelect = { chosen ->
                val b = NotesBackend.entries.firstOrNull { it.label == chosen } ?: NotesBackend.JOPLIN_SERVER
                cfg = cfg.copy(notesBackend = b.id)
                ConfigStore.save(ctx, cfg)
            },
        )
        if (selectedNotesBackend == NotesBackend.JOPLIN_SERVER) {
            OutlinedTextField(
                value = cfg.joplinServerUrl,
                onValueChange = { cfg = cfg.copy(joplinServerUrl = it) },
                label = { Text("Joplin Server URL (e.g. https://joplin.example.ts.net)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = cfg.joplinEmail,
                onValueChange = { cfg = cfg.copy(joplinEmail = it) },
                label = { Text("Joplin Account Email") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = joplinPassInput,
                onValueChange = { joplinPassInput = it },
                label = { Text(if (hasJoplinPass) "Joplin Account Password (saved — paste to replace)" else "Joplin Account Password") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = joplinE2eePassInput,
                onValueChange = { joplinE2eePassInput = it },
                label = {
                    Text(
                        if (hasJoplinE2eePass) "Joplin E2EE Master Password (saved — paste to replace)"
                        else "Joplin E2EE Master Password (for encrypted read & write)",
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = cfg.joplinDefaultNotebook,
                onValueChange = { cfg = cfg.copy(joplinDefaultNotebook = it) },
                label = { Text("Default Joplin Notebook (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = {
                    persist()
                    notesTestOk = null
                    notesTestStatus = "Testing Joplin Server & E2EE…"
                    scope.launch {
                        val pass = SecretStore.read(ctx, ConfigStore.SECRET_JOPLIN_PASS).orEmpty()
                        val e2eePass = SecretStore.read(ctx, ConfigStore.SECRET_JOPLIN_E2EE_PASS)
                        val res = withContext(Dispatchers.IO) {
                            NotesClient(OpenAiClient.defaultHttpClient()).testJoplinServer(
                                cfg.joplinServerUrl,
                                cfg.joplinEmail,
                                pass,
                                e2eePass,
                            )
                        }
                        res.fold(
                            onSuccess = {
                                notesTestOk = true
                                notesTestStatus = it
                            },
                            onFailure = {
                                notesTestOk = false
                                notesTestStatus = "Joplin failed: ${it.message}"
                            },
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Test Joplin Server & E2EE") }
            notesTestStatus?.let { InlineTestBanner(text = it, ok = notesTestOk) }
            Text(
                "With your Joplin E2EE Master Password saved in Android Keystore, Sovervox decrypts and encrypts notes locally (AES-256-GCM JED01/StringV1) so your notes remain end-to-end encrypted on your server.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (selectedNotesBackend == NotesBackend.NEXTCLOUD_NOTES) {
            OutlinedButton(
                onClick = {
                    persist()
                    notesTestOk = null
                    notesTestStatus = "Testing Nextcloud Notes…"
                    scope.launch {
                        val pass = SecretStore.read(ctx, ConfigStore.SECRET_NEXTCLOUD_PASS).orEmpty()
                        val res = withContext(Dispatchers.IO) {
                            NotesClient(OpenAiClient.defaultHttpClient()).testNextcloudNotes(cfg.nextcloudUrl, cfg.nextcloudUsername, pass)
                        }
                        res.fold(
                            onSuccess = {
                                notesTestOk = true
                                notesTestStatus = it
                            },
                            onFailure = {
                                notesTestOk = false
                                notesTestStatus = "Nextcloud Notes failed: ${it.message}"
                            },
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Test Nextcloud Notes") }
            notesTestStatus?.let { InlineTestBanner(text = it, ok = notesTestOk) }
        }

        HorizontalDivider()
        Text("Apps, Weather, Search & Confirmations", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        ToggleRow("Use Fahrenheit (°F) for weather forecasts", cfg.weatherFahrenheit) {
            cfg = cfg.copy(weatherFahrenheit = it)
            ConfigStore.save(ctx, cfg)
        }
        OutlinedTextField(
            value = cfg.searxngUrl,
            onValueChange = { cfg = cfg.copy(searxngUrl = it) },
            label = { Text("SearXNG URL (optional self-hosted web search)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        val installedMapsApps = remember(statusText) {
            val pm = ctx.packageManager
            runCatching {
                pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")), android.content.pm.PackageManager.MATCH_ALL)
            }.getOrDefault(emptyList())
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it !in setOf("com.ubercab", "me.lyft.android", "us.zoom.videomeetings", ctx.packageName) }
                .map { pkg ->
                    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                    pkg to "$label ($pkg)"
                }
                .sortedBy { it.second.lowercase() }
        }
        if (installedMapsApps.isNotEmpty()) {
            val mapsOptions = listOf("System default") + installedMapsApps.map { it.second }
            val currentMaps = installedMapsApps.firstOrNull { it.first == cfg.preferredMapsPackage }?.second
                ?: cfg.preferredMapsPackage.ifBlank { "System default" }
            DropdownSelector(
                label = "Maps App",
                selectedValue = currentMaps,
                options = mapsOptions,
                onSelect = { chosen ->
                    val pkg = installedMapsApps.firstOrNull { it.second == chosen }?.first.orEmpty()
                    cfg = cfg.copy(preferredMapsPackage = pkg, preferredMapsPackageExplicit = true)
                    ConfigStore.save(ctx, cfg)
                },
            )
        }
        val installedClockApps = remember(statusText) {
            val pm = ctx.packageManager
            runCatching {
                pm.queryIntentActivities(Intent(android.provider.AlarmClock.ACTION_SET_ALARM), android.content.pm.PackageManager.MATCH_ALL)
            }.getOrDefault(emptyList())
                .map { it.activityInfo.packageName }
                .distinct()
                .map { pkg ->
                    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
                    pkg to "$label ($pkg)"
                }
                .sortedBy { it.second.lowercase() }
        }
        if (installedClockApps.isNotEmpty()) {
            val clockOptions = listOf("System default") + installedClockApps.map { it.second }
            val currentClock = installedClockApps.firstOrNull { it.first == cfg.preferredClockPackage }?.second
                ?: cfg.preferredClockPackage.ifBlank { "System default" }
            DropdownSelector(
                label = "Clock App (Alarms)",
                selectedValue = currentClock,
                options = clockOptions,
                onSelect = { chosen ->
                    val pkg = installedClockApps.firstOrNull { it.second == chosen }?.first.orEmpty()
                    cfg = cfg.copy(preferredClockPackage = pkg)
                    ConfigStore.save(ctx, cfg)
                },
            )
        }

        val mediaApps = remember(statusText) { MediaLauncher.installedMediaApps(ctx) }
        if (mediaApps.isNotEmpty()) {
            val mediaLabels = mediaApps.map { "${it.label} (${it.packageName})" }
            val musicValue = mediaApps.firstOrNull { it.packageName == cfg.preferredMusicPackage }
                ?.let { "${it.label} (${it.packageName})" } ?: cfg.preferredMusicPackage
            DropdownSelector(
                label = "Music App",
                selectedValue = musicValue,
                options = mediaLabels,
                onSelect = { chosen ->
                    mediaApps.firstOrNull { "${it.label} (${it.packageName})" == chosen }?.let {
                        cfg = cfg.copy(preferredMusicPackage = it.packageName)
                        ConfigStore.save(ctx, cfg)
                    }
                },
            )
            val podcastValue = mediaApps.firstOrNull { it.packageName == cfg.preferredPodcastPackage }
                ?.let { "${it.label} (${it.packageName})" } ?: cfg.preferredPodcastPackage
            DropdownSelector(
                label = "Podcast App",
                selectedValue = podcastValue,
                options = mediaLabels,
                onSelect = { chosen ->
                    mediaApps.firstOrNull { "${it.label} (${it.packageName})" == chosen }?.let {
                        cfg = cfg.copy(preferredPodcastPackage = it.packageName)
                        ConfigStore.save(ctx, cfg)
                    }
                },
            )
        }
        OutlinedTextField(
            value = cfg.preferredMusicPackage,
            onValueChange = { cfg = cfg.copy(preferredMusicPackage = it) },
            label = { Text("Music App Package (optional manual override)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.preferredPodcastPackage,
            onValueChange = { cfg = cfg.copy(preferredPodcastPackage = it) },
            label = { Text("Podcast App Package (optional manual override)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        val installedChatApps = remember(statusText) { ChatApps.installed(ctx) }
        if (installedChatApps.isNotEmpty()) {
            val chatOptions = listOf("System default") + installedChatApps.map { "${it.label} (${it.packageName})" }
            val callValue = installedChatApps.firstOrNull { it.id == cfg.preferredCallApp }?.let { "${it.label} (${it.packageName})" }
                ?: "System default"
            val msgValue = installedChatApps.firstOrNull { it.id == cfg.preferredMessageApp }?.let { "${it.label} (${it.packageName})" }
                ?: "System default"
            DropdownSelector(
                label = "Call App",
                selectedValue = callValue,
                options = chatOptions,
                onSelect = { chosen ->
                    val app = installedChatApps.firstOrNull { "${it.label} (${it.packageName})" == chosen }
                    cfg = cfg.copy(preferredCallApp = app?.id.orEmpty())
                    ConfigStore.save(ctx, cfg)
                },
            )
            DropdownSelector(
                label = "Message App",
                selectedValue = msgValue,
                options = chatOptions,
                onSelect = { chosen ->
                    val app = installedChatApps.firstOrNull { "${it.label} (${it.packageName})" == chosen }
                    cfg = cfg.copy(preferredMessageApp = app?.id.orEmpty())
                    ConfigStore.save(ctx, cfg)
                },
            )
            Text(
                "System default keeps the normal dialer and SMS app. Sovervox only uses another app when you name it (\"text her on Signal\") or reply to a message that arrived there; these dropdowns are the fallback. Signal and Telegram open the chat (message copied to the clipboard); OpenBubbles and WhatsApp prefill the text.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ToggleRow("Place call directly after tapping Call Now", cfg.directCallAfterConfirm) { cfg = cfg.copy(directCallAfterConfirm = it) }
        ToggleRow("Send SMS directly after tapping Send SMS", cfg.directSmsAfterConfirm) { cfg = cfg.copy(directSmsAfterConfirm = it) }

        val writableCals = remember(statusText) { CalendarHelper.writableCalendars(ctx) }
        if (writableCals.isNotEmpty()) {
            val calOptions = listOf("Automatic (Primary)") + writableCals.map { "${it.name} (${it.account})" }
            val currentCalName = writableCals.firstOrNull { it.id == cfg.preferredCalendarId }
                ?.let { "${it.name} (${it.account})" }
                ?: "Automatic (Primary)"
            DropdownSelector(
                label = "Default Calendar",
                selectedValue = currentCalName,
                options = calOptions,
                onSelect = { chosen ->
                    val cal = writableCals.firstOrNull { "${it.name} (${it.account})" == chosen }
                    cfg = cfg.copy(preferredCalendarId = cal?.id)
                    ConfigStore.save(ctx, cfg)
                },
            )
        }

        Spacer(Modifier.height(4.dp))
        Button(onClick = ::persist, modifier = Modifier.fillMaxWidth()) {
            Text("Save Settings")
        }
        statusText?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun DropdownSelector(
    label: String,
    selectedValue: String,
    options: List<String>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        selectedValue.ifBlank { "Select…" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.heightIn(max = 360.dp),
            ) {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text = { Text(opt) },
                        onClick = {
                            onSelect(opt)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineTestBanner(text: String, ok: Boolean?) {
    val bg = when (ok) {
        true -> MaterialTheme.colorScheme.secondaryContainer
        false -> MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
        null -> MaterialTheme.colorScheme.primaryContainer
    }
    val fg = when (ok) {
        true -> MaterialTheme.colorScheme.secondary
        false -> MaterialTheme.colorScheme.error
        null -> MaterialTheme.colorScheme.primary
    }
    androidx.compose.material3.Surface(
        color = bg,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = fg,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
