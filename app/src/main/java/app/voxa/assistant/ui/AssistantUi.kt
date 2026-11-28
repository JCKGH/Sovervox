package app.voxa.assistant.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.voxa.assistant.assistant.AssistantController
import app.voxa.assistant.assistant.ChatItem
import app.voxa.assistant.assistant.ChatRole
import app.voxa.assistant.assistant.ConfirmKind
import app.voxa.assistant.assistant.PendingConfirmation

private val VoxaDarkColors = darkColorScheme(
    primary = Color(0xFF7CB2FF),
    onPrimary = Color(0xFF0A1424),
    secondary = Color(0xFF9AC5B0),
    background = Color(0xFF0E1117),
    surface = Color(0xFF151923),
    surfaceVariant = Color(0xFF1D2330),
    onBackground = Color(0xFFE6EBF5),
    onSurface = Color(0xFFE6EBF5),
    onSurfaceVariant = Color(0xFFA0AEC0),
    error = Color(0xFFFF6B6B),
    outline = Color(0xFF2B3445),
)

@Composable
fun VoxaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = VoxaDarkColors, content = content)
}

@Composable
fun AssistantOverlaySheet(
    controller: AssistantController,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.72f)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            AssistantChatPane(
                controller = controller,
                onClose = onDismiss,
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding(),
            )
        }
    }
}

@Composable
fun AssistantChatPane(
    controller: AssistantController,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val ui by controller.state.collectAsState()
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(ui.messages.size) {
        if (ui.messages.isNotEmpty()) {
            listState.animateScrollToItem(ui.messages.lastIndex)
        }
    }

    Column(modifier = modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Voxa",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                ui.statusLine?.let { status ->
                    Spacer(Modifier.width(10.dp))
                    Text(
                        status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.messages.isNotEmpty()) {
                    IconButton(onClick = { controller.clearConversation() }) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Clear chat", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (onClose != null) {
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Screen context chip (only visible when Android supplied AssistStructure / Screenshot)
        if (ui.screenAvailable) {
            Spacer(Modifier.height(4.dp))
            FilterChip(
                selected = ui.includeScreenOnNextTurn,
                onClick = { controller.toggleIncludeScreen() },
                leadingIcon = { Icon(Icons.Default.ScreenshotMonitor, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = {
                    val suffix = ui.screenPackage?.substringAfterLast('.')?.let { " ($it)" }.orEmpty()
                    Text(
                        if (ui.includeScreenOnNextTurn) "Screen attached for next question$suffix"
                        else "Ask about this screen$suffix",
                    )
                },
            )
        }

        // Mandatory confirmation card for Calls, SMS, and Message Replies
        ui.pendingConfirmation?.let { card ->
            Spacer(Modifier.height(8.dp))
            ConfirmationCard(
                card = card,
                onApprove = { controller.resolveConfirmation(true) },
                onCancel = { controller.resolveConfirmation(false) },
            )
        }

        Spacer(Modifier.height(8.dp))

        // Message stream
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (ui.messages.isEmpty()) {
                item {
                    Text(
                        "Tap the mic or type to ask Venice AI, control Home Assistant, add DAVx5 calendar events & Nextcloud reminders, route in HERE WeGo, or place confirmed calls/texts.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 24.dp, horizontal = 4.dp),
                    )
                }
            }
            items(ui.messages, key = { it.id }) { msg ->
                ChatBubble(msg)
            }
        }

        Spacer(Modifier.height(10.dp))

        // Composer + Voice button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = { Text("Ask anything…") },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            )
            if (draft.isNotBlank()) {
                IconButton(
                    onClick = {
                        val toSend = draft
                        draft = ""
                        controller.sendText(toSend)
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = MaterialTheme.colorScheme.onPrimary)
                }
            } else {
                IconButton(
                    onClick = {
                        if (ui.listening || ui.busy) controller.stopCurrent() else controller.startVoiceTurn()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            if (ui.listening) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary,
                        ),
                ) {
                    Icon(
                        if (ui.listening || ui.busy) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = if (ui.listening) "Stop listening" else "Speak",
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmationCard(
    card: PendingConfirmation,
    onApprove: () -> Unit,
    onCancel: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (card.kind == ConfirmKind.CALL) Icons.Default.Call else Icons.Default.Sms,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(card.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(card.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            card.bodyPreview?.let { body ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        body,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Cancel")
                }
                Button(
                    onClick = onApprove,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(card.confirmLabel)
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(item: ChatItem) {
    val isUser = item.role == ChatRole.USER
    val bg = when (item.role) {
        ChatRole.USER -> MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
        ChatRole.ASSISTANT -> MaterialTheme.colorScheme.surfaceVariant
        ChatRole.TOOL_NOTE -> Color(0xFF172721)
        ChatRole.ERROR -> MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
    }
    val fg = when (item.role) {
        ChatRole.ERROR -> MaterialTheme.colorScheme.error
        ChatRole.TOOL_NOTE -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurface
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = bg,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
            modifier = Modifier.fillMaxWidth(if (isUser) 0.85f else 0.94f),
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                if (item.attachedScreen) {
                    Text(
                        "Screen context included",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(2.dp))
                }
                if (item.role == ChatRole.ASSISTANT) {
                    val styled = remember(item.text) {
                        MarkdownFormatter.parse(
                            markdown = item.text,
                            codeBg = Color(0xFF0E131D),
                            codeFg = Color(0xFF9AC5B0),
                            headingColor = Color(0xFFE6EBF5),
                        )
                    }
                    Text(styled, style = MaterialTheme.typography.bodyMedium, color = fg)
                } else {
                    Text(item.text, style = MaterialTheme.typography.bodyMedium, color = fg)
                }
            }
        }
    }
}
