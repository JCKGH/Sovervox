package app.voxa.assistant.ui

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import app.voxa.assistant.VoxaApp
import app.voxa.assistant.config.ConfigStore
import app.voxa.assistant.config.SecretStore
import app.voxa.assistant.integrations.HomeAssistantClient
import app.voxa.assistant.integrations.NextcloudCalDavClient
import app.voxa.assistant.llm.OpenAiClient
import app.voxa.assistant.system.CalendarHelper
import app.voxa.assistant.system.MessageBuffer
import app.voxa.assistant.voice.LocalModelManager
import app.voxa.assistant.voice.LocalVoiceBundle
import app.voxa.assistant.voice.WakeWordService
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val controller = VoxaApp.instance.controller
        val startVoice = intent?.action == Intent.ACTION_VOICE_COMMAND

        setContent {
            VoxaTheme {
                MainShell(controller = controller, autoStartVoice = startVoice)
            }
        }
    }
}

@Composable
private fun MainShell(
    controller: app.voxa.assistant.assistant.AssistantController,
    autoStartVoice: Boolean,
) {
    var tab by remember { mutableIntStateOf(0) }
    var startedVoice by remember { mutableStateOf(false) }
        if (autoStartVoice && !startedVoice) {
            startedVoice = true
            controller.startVoiceTurn()
        }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null) },
                    label = { Text("Assistant") },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Settings") },
                )
            }
        },
    ) { inner ->
        when (tab) {
            0 -> AssistantChatPane(
                controller = controller,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner)
                    .imePadding(),
            )
            1 -> SettingsScreen(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(inner),
            )
        }
    }
}

@Composable
private fun SettingsScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cfg by remember { mutableStateOf(ConfigStore.load(ctx)) }
    var llmKeyInput by remember { mutableStateOf("") }
    var haTokenInput by remember { mutableStateOf("") }
    var ncPassInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }
    var downloadLabel by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var modelRefreshTick by remember { mutableIntStateOf(0) }
    val wakeRunning by WakeWordService.running.collectAsState()

    val hasLlmKey = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_LLM_KEY) }
    val hasHaToken = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_HA_TOKEN) }
    val hasNcPass = remember(statusText) { SecretStore.has(ctx, ConfigStore.SECRET_NEXTCLOUD_PASS) }

    val permsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val granted = results.count { it.value }
        statusText = "Granted $granted of ${results.size} requested permissions."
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
        if (cfg.wakeWordEnabled) {
            WakeWordService.stop(ctx)
            WakeWordService.start(ctx)
        } else {
            WakeWordService.stop(ctx)
        }
        statusText = "Settings saved securely (Android Keystore)."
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
                Text("Set Default Asst")
            }
        }
        OutlinedButton(
            onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            val enabled = MessageBuffer.isEnabled(ctx)
            Text(if (enabled) "Message Reader Enabled (Notification Access)" else "Enable Message Reader (Notification Access)")
        }

        HorizontalDivider()
        Text("AI Brain (Venice AI / OpenAI-Compatible)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.llmBaseUrl,
            onValueChange = { cfg = cfg.copy(llmBaseUrl = it) },
            label = { Text("API Base URL (Venice or local tailnet LLM)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = llmKeyInput,
            onValueChange = { llmKeyInput = it },
            label = { Text(if (hasLlmKey) "API Key (saved in Keystore — paste to replace)" else "API Key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.llmModel,
            onValueChange = { cfg = cfg.copy(llmModel = it) },
            label = { Text("Chat / Tool Model (e.g. deepseek-v4-1-flash-1017-uncensored)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.visionModel,
            onValueChange = { cfg = cfg.copy(visionModel = it) },
            label = { Text("Screen Vision Model (for screenshots)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        ToggleRow("Disable reasoning/thinking tokens (faster voice)", cfg.disableThinking) { cfg = cfg.copy(disableThinking = it) }
        ToggleRow("Enable Venice built-in web search (when no SearXNG)", cfg.enableVeniceWebSearch) { cfg = cfg.copy(enableVeniceWebSearch = it) }

        OutlinedButton(
            onClick = {
                persist()
                statusText = "Testing LLM connection…"
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        OpenAiClient().fetchModels(cfg.llmBaseUrl, SecretStore.read(ctx, ConfigStore.SECRET_LLM_KEY))
                    }
                    statusText = res.fold(
                        onSuccess = { "LLM connected: ${it.size} models available (e.g. ${it.take(3).joinToString(", ")})" },
                        onFailure = { "LLM test failed: ${it.message}" },
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Test AI Connection") }

        HorizontalDivider()
        Text("Always-On Local Wake Word (On-Device)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        ToggleRow(
            if (wakeRunning) "Always-on wake word (Listening locally)" else "Always-on wake word (Off)",
            cfg.wakeWordEnabled,
        ) { enabled ->
            cfg = cfg.copy(wakeWordEnabled = enabled)
            ConfigStore.save(ctx, cfg)
            if (enabled) WakeWordService.start(ctx) else WakeWordService.stop(ctx)
        }
        OutlinedTextField(
            value = cfg.wakePhrase,
            onValueChange = { cfg = cfg.copy(wakePhrase = it) },
            label = { Text("Wake phrase(s), comma-separated (e.g. Hey Voxa, Hey Computer)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Runs locally via sherpa-onnx KWS + Silero VAD. Audio never leaves your phone while waiting for the wake phrase. Set Voxa's battery usage to Unrestricted in Android App Info for reliable background listening.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        HorizontalDivider()
        Text("On-Device Speech Models (Local STT & TTS)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        ToggleRow("Prefer on-device Parakeet STT when downloaded", cfg.useLocalStt) { cfg = cfg.copy(useLocalStt = it) }
        ToggleRow("Prefer on-device Kokoro/Kitten TTS when downloaded", cfg.useLocalTts) { cfg = cfg.copy(useLocalTts = it) }
        ToggleRow("Use compact Kitten Nano voice instead of Kokoro", cfg.preferKittenTts) { cfg = cfg.copy(preferKittenTts = it) }
        ToggleRow("Offline fast-path (timers, alarms, flashlight, media)", cfg.offlineFastPathEnabled) { cfg = cfg.copy(offlineFastPathEnabled = it) }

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
        OutlinedTextField(
            value = cfg.sttModel,
            onValueChange = { cfg = cfg.copy(sttModel = it) },
            label = { Text("STT Model (e.g. nvidia/parakeet-tdt-0.6b-v3)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.ttsBaseUrl,
            onValueChange = { cfg = cfg.copy(ttsBaseUrl = it) },
            label = { Text("TTS Base URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.ttsModel,
            onValueChange = { cfg = cfg.copy(ttsModel = it) },
            label = { Text("TTS Model (e.g. tts-kokoro)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.ttsVoice,
            onValueChange = { cfg = cfg.copy(ttsVoice = it) },
            label = { Text("TTS Voice (e.g. af_heart)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        ToggleRow("Speak replies aloud", cfg.speakReplies) { cfg = cfg.copy(speakReplies = it) }

        HorizontalDivider()
        Text("Home Assistant (Tailnet HTTPS)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.homeAssistantUrl,
            onValueChange = { cfg = cfg.copy(homeAssistantUrl = it) },
            label = { Text("Home Assistant URL (e.g. https://homeassistant.example.ts.net)") },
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
                statusText = "Testing Home Assistant…"
                scope.launch {
                    val token = SecretStore.read(ctx, ConfigStore.SECRET_HA_TOKEN).orEmpty()
                    val res = withContext(Dispatchers.IO) {
                        HomeAssistantClient(OpenAiClient.defaultHttpClient()).testConnection(cfg.homeAssistantUrl, token)
                    }
                    statusText = res.fold(
                        onSuccess = { "Home Assistant OK: $it" },
                        onFailure = { "Home Assistant failed: ${it.message}" },
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Test Home Assistant") }

        HorizontalDivider()
        Text("Nextcloud Reminders (CalDAV VTODO → Tasks.org)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.nextcloudUrl,
            onValueChange = { cfg = cfg.copy(nextcloudUrl = it) },
            label = { Text("Nextcloud URL (e.g. https://nextcloud.example.ts.net)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.nextcloudUsername,
            onValueChange = { cfg = cfg.copy(nextcloudUsername = it) },
            label = { Text("Nextcloud Username") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = ncPassInput,
            onValueChange = { ncPassInput = it },
            label = { Text(if (hasNcPass) "App Password (saved — paste to replace)" else "Nextcloud App Password") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.nextcloudDefaultTaskList,
            onValueChange = { cfg = cfg.copy(nextcloudDefaultTaskList = it) },
            label = { Text("Default Task List Name (blank = first list)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = {
                persist()
                statusText = "Testing Nextcloud CalDAV…"
                scope.launch {
                    val pass = SecretStore.read(ctx, ConfigStore.SECRET_NEXTCLOUD_PASS).orEmpty()
                    val res = withContext(Dispatchers.IO) {
                        NextcloudCalDavClient(OpenAiClient.defaultHttpClient()).listTaskLists(cfg.nextcloudUrl, cfg.nextcloudUsername, pass)
                    }
                    statusText = res.fold(
                        onSuccess = { lists -> "Nextcloud OK: found ${lists.size} task list(s): ${lists.joinToString { it.name }}" },
                        onFailure = { "Nextcloud failed: ${it.message}" },
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Test Nextcloud Reminders") }

        HorizontalDivider()
        Text("Apps, Search & Confirmations", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = cfg.searxngUrl,
            onValueChange = { cfg = cfg.copy(searxngUrl = it) },
            label = { Text("Private SearXNG URL (optional, e.g. https://searxng.example.ts.net)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.preferredMapsPackage,
            onValueChange = { cfg = cfg.copy(preferredMapsPackage = it) },
            label = { Text("Maps Package (HERE WeGo = com.here.app.maps)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = cfg.preferredClockPackage,
            onValueChange = { cfg = cfg.copy(preferredClockPackage = it) },
            label = { Text("Clock Package (Google Clock = com.google.android.deskclock)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        ToggleRow("Place call directly after tapping Call Now", cfg.directCallAfterConfirm) { cfg = cfg.copy(directCallAfterConfirm = it) }
        ToggleRow("Send SMS directly after tapping Send SMS", cfg.directSmsAfterConfirm) { cfg = cfg.copy(directSmsAfterConfirm = it) }

        val writableCals = remember(statusText) { CalendarHelper.writableCalendars(ctx) }
        if (writableCals.isNotEmpty()) {
            var calMenuOpen by remember { mutableStateOf(false) }
            val currentCalName = writableCals.firstOrNull { it.id == cfg.preferredCalendarId }?.name ?: "Automatic (Primary)"
            androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = { calMenuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Default Calendar: $currentCalName")
                }
                DropdownMenu(expanded = calMenuOpen, onDismissRequest = { calMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Automatic (Primary)") },
                        onClick = {
                            cfg = cfg.copy(preferredCalendarId = null)
                            calMenuOpen = false
                        },
                    )
                    writableCals.forEach { cal ->
                        DropdownMenuItem(
                            text = { Text("${cal.name} (${cal.account})") },
                            onClick = {
                                cfg = cfg.copy(preferredCalendarId = cal.id)
                                calMenuOpen = false
                            },
                        )
                    }
                }
            }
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
