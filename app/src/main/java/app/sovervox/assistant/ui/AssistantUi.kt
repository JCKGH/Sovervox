package app.sovervox.assistant.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import app.sovervox.assistant.assistant.AssistantController
import app.sovervox.assistant.assistant.ChatItem
import app.sovervox.assistant.assistant.ChatRole
import app.sovervox.assistant.assistant.ConfirmKind
import app.sovervox.assistant.assistant.PendingConfirmation
import kotlinx.coroutines.delay

private val SovervoxDarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF06131F),
    primaryContainer = Color(0xFF0E293D),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = Color(0xFF5EEAD4),
    onSecondary = Color(0xFF05201C),
    secondaryContainer = Color(0xFF0F2D2A),
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFF818CF8),
    background = Color(0xFF080C14),
    surface = Color(0xFF0F1521),
    surfaceVariant = Color(0xFF172031),
    onBackground = Color(0xFFEDF2FA),
    onSurface = Color(0xFFEDF2FA),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFF87171),
    onError = Color(0xFF280909),
    outline = Color(0xFF233046),
    outlineVariant = Color(0xFF1A2436),
)

@Composable
fun VoxaTheme(
    useDynamicColors: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val ctx = LocalContext.current
    val dynamic = useDynamicColors ?: remember(ctx) {
        app.sovervox.assistant.config.ConfigStore.load(ctx).useDynamicColors
    }
    val scheme = if (dynamic) dynamicDarkColorScheme(ctx) else SovervoxDarkColors
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Crisp Sovervox shield + animated waveform emblem for headers and empty states. */
@Composable
fun SovervoxEmblem(
    active: Boolean = false,
    sizeDp: Int = 26,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "sovervox_wave")
    val pulse by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )
    val scale = if (active) pulse else 0.85f
    Canvas(modifier = modifier.size(sizeDp.dp)) {
        val w = size.width
        val h = size.height
        val grad = Brush.linearGradient(
            colors = listOf(Color(0xFF5EEAD4), Color(0xFF38BDF8), Color(0xFF818CF8)),
            start = Offset(0f, 0f),
            end = Offset(w, h),
        )
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.50f, h * 0.08f)
            lineTo(w * 0.88f, h * 0.22f)
            lineTo(w * 0.88f, h * 0.52f)
            cubicTo(w * 0.88f, h * 0.74f, w * 0.71f, h * 0.88f, w * 0.50f, h * 0.94f)
            cubicTo(w * 0.29f, h * 0.88f, w * 0.12f, h * 0.74f, w * 0.12f, h * 0.52f)
            lineTo(w * 0.12f, h * 0.22f)
            close()
        }
        drawPath(path = path, color = Color(0xFF111C2D))
        drawPath(path = path, brush = grad, style = Stroke(width = w * 0.065f))

        val bars = floatArrayOf(0.18f, 0.34f, 0.48f, 0.34f, 0.18f)
        val xs = floatArrayOf(0.30f, 0.40f, 0.50f, 0.60f, 0.70f)
        val cy = h * 0.51f
        for (i in bars.indices) {
            val factor = if (active && i % 2 == 1) (1.25f - scale * 0.45f) else scale
            val half = (h * bars[i] * 0.5f) * factor
            drawLine(
                brush = grad,
                start = Offset(w * xs[i], cy - half),
                end = Offset(w * xs[i], cy + half),
                strokeWidth = w * 0.068f,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
fun AssistantOverlaySheet(
    controller: AssistantController,
    onDismiss: () -> Unit,
    onOpenFull: () -> Unit = {},
) {
    val ui by controller.state.collectAsState()
    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.50f).dp.coerceAtLeast(240.dp)
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val dragDensity = androidx.compose.ui.platform.LocalDensity.current
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    val dismissThresholdPx = with(dragDensity) { 110.dp.toPx() }
    val openThresholdPx = with(dragDensity) { 70.dp.toPx() }

    val isActive = ui.busy || ui.listening || ui.speaking || ui.pendingConfirmation != null ||
        ui.pendingUnlock != null || ui.cameraMode

    if (ui.cameraMode) {
        CameraCaptureLayer(
            onClose = { controller.exitCameraMode() },
            onCaptured = { bmp -> controller.attachInlineCameraPhoto(bmp) },
        )
        return
    }

    LaunchedEffect(isActive) {
        // Every time the assistant finishes speaking/listening/thinking, reset the 30s idle countdown
        lastInteractionMs = System.currentTimeMillis()
    }
    LaunchedEffect(isActive) {
        if (isActive) return@LaunchedEffect
        // Poll instead of sleeping once: a reply can take longer than the window, and hiding
        // mid-turn cancels the request (onHide -> stopCurrent), losing the answer entirely.
        while (true) {
            val latest = controller.state.value
            val busyNow = latest.busy || latest.listening || latest.speaking ||
                latest.pendingConfirmation != null || latest.pendingUnlock != null
            if (!busyNow && System.currentTimeMillis() - lastInteractionMs >= 30_000L) {
                onDismiss()
                return@LaunchedEffect
            }
            delay(1_000L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.35f))
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val rootView = androidx.compose.ui.platform.LocalView.current.rootView
        // The session window is ADJUST_PAN, and whether (and how far) the system pans it varies.
        // Padding by the raw IME height double-counts when it does pan (sheet lands at the top of
        // the screen) and is required when it doesn't. Subtract the window's own vertical offset so
        // the sheet's bottom always ends up exactly at the keyboard's top edge.
        var rootOffsetY by remember { mutableIntStateOf(0) }
        LaunchedEffect(rootView) {
            val loc = IntArray(2)
            while (true) {
                rootView.getLocationOnScreen(loc)
                rootOffsetY = loc[1]
                delay(50)
            }
        }
        val imeBottomPx = WindowInsets.ime.getBottom(density)
        val navBottomPx = WindowInsets.navigationBars.getBottom(density)
        // Outer padding only lifts the surface clear of the keyboard. With no keyboard the sheet
        // runs to the very bottom edge; the nav bar inset is applied inside the pane instead.
        val bottomInsetPx = (imeBottomPx + rootOffsetY).coerceAtLeast(0)
        val bottomInset = with(density) { bottomInsetPx.toDp() }
        val innerNavInset = with(density) { (if (imeBottomPx > 0) 0 else navBottomPx).toDp() }
        val surfaceColor = MaterialTheme.colorScheme.surface
        // Square the top corners off as the sheet is dragged open so it reads as growing into the
        // full app instead of a small card being flicked upward.
        val openProgress = (-dragOffsetPx / openThresholdPx).coerceIn(0f, 1f)
        val sheetShape = RoundedCornerShape(topStart = 22.dp * (1f - openProgress), topEnd = 22.dp * (1f - openProgress))
        val topBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.85f)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, dragOffsetPx.roundToInt()) }
                // Fill the strip revealed underneath while dragging upwards with the sheet colour,
                // otherwise the scrimmed app shows through and it looks like the card is sliding.
                .drawBehind {
                    val gap = (-dragOffsetPx).coerceAtLeast(0f)
                    if (gap > 0f) {
                        drawRect(
                            color = surfaceColor,
                            topLeft = Offset(0f, size.height),
                            size = Size(size.width, gap),
                        )
                    }
                }
                .padding(bottom = bottomInset)
                .statusBarsPadding()
                .displayCutoutPadding()
                .wrapContentHeight()
                .heightIn(max = maxSheetHeight)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial)
                            lastInteractionMs = System.currentTimeMillis()
                        }
                    }
                }
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = { lastInteractionMs = System.currentTimeMillis() },
                ),
            shape = sheetShape,
            color = surfaceColor,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawWithContent {
                        drawContent()
                        // Draw subtle border ONLY along the top edge & top rounded corners so left, right,
                        // and bottom edges merge seamlessly into the screen edges.
                        val r = 22.dp.toPx()
                        val stroke = 1.dp.toPx()
                        val half = stroke / 2f
                        val topPath = androidx.compose.ui.graphics.Path().apply {
                            moveTo(half, r)
                            arcTo(
                                rect = androidx.compose.ui.geometry.Rect(half, half, 2f * r, 2f * r),
                                startAngleDegrees = 180f,
                                sweepAngleDegrees = 90f,
                                forceMoveTo = false,
                            )
                            lineTo(size.width - r, half)
                            arcTo(
                                rect = androidx.compose.ui.geometry.Rect(size.width - 2f * r, half, size.width - half, 2f * r),
                                startAngleDegrees = 270f,
                                sweepAngleDegrees = 90f,
                                forceMoveTo = false,
                            )
                        }
                        drawPath(path = topPath, color = topBorderColor, style = Stroke(width = stroke))
                    },
            ) {
                AssistantChatPane(
                    controller = controller,
                    onClose = null,
                    compact = true,
                    onUserInteraction = { lastInteractionMs = System.currentTimeMillis() },
                    // Bottom insets (nav bar / keyboard) are applied once by the sheet's surface.
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = innerNavInset),
                    handleModifier = Modifier.pointerInput(dismissThresholdPx, openThresholdPx) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                when {
                                    dragOffsetPx > dismissThresholdPx -> {
                                        dragOffsetPx = 0f
                                        onDismiss()
                                    }
                                    dragOffsetPx < -openThresholdPx -> {
                                        dragOffsetPx = 0f
                                        onOpenFull()
                                    }
                                    else -> dragOffsetPx = 0f
                                }
                            },
                            onDragCancel = { dragOffsetPx = 0f },
                        ) { _, dy ->
                            lastInteractionMs = System.currentTimeMillis()
                            dragOffsetPx = (dragOffsetPx + dy).coerceIn(-320f, 720f)
                        }
                    },
                )
            }
        }
    }
}

@Composable
fun AssistantChatPane(
    controller: AssistantController,
    onClose: (() -> Unit)? = null,
    compact: Boolean = false,
    onUserInteraction: () -> Unit = {},
    modifier: Modifier = Modifier,
    handleModifier: Modifier = Modifier,
) {
    val ui by controller.state.collectAsState()
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                controller.refreshScreenAccessState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(ui.messages.size, ui.pendingConfirmation) {
        if (ui.messages.isNotEmpty()) {
            // The confirmation card is the last list item when present; keep it in view.
            val target = if (ui.pendingConfirmation != null) ui.messages.size else ui.messages.lastIndex
            listState.animateScrollToItem(target)
        }
    }

    Column(modifier = modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (compact) {
            // Subtle bottom-sheet drag pill
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(22.dp)
                    .then(handleModifier),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.outline),
                )
            }
        }
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SovervoxEmblem(active = ui.listening || ui.busy || ui.speaking, sizeDp = 26)
                Spacer(Modifier.width(9.dp))
                Text(
                    "Sovervox",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                val pillText = ui.statusLine ?: if (ui.speaking) "Speaking…" else null
                pillText?.let { status ->
                    Spacer(Modifier.width(10.dp))
                    Surface(
                        color = if (ui.listening) MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                        else MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            status,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (ui.listening) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.messages.isNotEmpty()) {
                    IconButton(onClick = {
                        onUserInteraction()
                        controller.clearConversation()
                    }) {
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

        // Android's own screen-reading switches (GrapheneOS defaults both to OFF). Without them the
        // system never calls onHandleAssist/onHandleScreenshot, so Sovervox is blind until fixed.
        if (ui.screenAccessOff && !ui.isDeviceLocked) {
            Spacer(Modifier.height(6.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.ScreenshotMonitor, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Let Sovervox see the screen", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        ui.screenAccessDetail ?: "Android is not sharing the screen with Sovervox.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            onUserInteraction()
                            controller.openScreenAccessSettings()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open Default Assistant Settings") }
                }
            }
        }

        // The user switched screen reading off in Settings: captures may still arrive, but nothing is used.
        if (ui.screenReadingOff && !ui.isDeviceLocked) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.ScreenshotMonitor,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "Screen reading off in Settings — ask by voice or typing",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Screen context is fully automatic (attached whenever available and the app isn't denylisted),
        // so the only status worth surfacing is when a protected app is being withheld — and for a
        // FLAG_SECURE window nothing is capturable at all, so the wording must say that instead.
        if (!ui.isDeviceLocked && ui.screenBlockedByDenylist) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.ScreenshotMonitor,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (ui.screenSecureWindow) {
                        "Protected app — Android hides this screen"
                    } else {
                        "Protected app — screen shared only when you ask"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // Seamless one-tap Unlock & Continue banner when a locked-screen request needs unlock
        ui.pendingUnlock?.let { lockedReq ->
            // Already unlocked (e.g. biometric unlock mid-turn): the card stays, but it is now a plain
            // Continue tap for the request that was made on the lock screen.
            val stillLocked = ui.isDeviceLocked
            val promptSnippet = lockedReq.prompt.trim().let {
                if (it.length <= 90) it else it.take(89).trimEnd() + "…"
            }
            val title = if (stillLocked) "Unlock required to continue" else "Continue your lock-screen request"
            val body = if (stillLocked) {
                lockedReq.reason
            } else {
                "“$promptSnippet” — not run yet."
            }
            val label = if (stillLocked) "Unlock & Continue" else "Continue"
            Spacer(Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.LockOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = {
                            onUserInteraction()
                            controller.requestUnlockAndContinue()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(label)
                    }
                }
            }
        }

        // Message stream (in compact overlay mode, wraps tightly until conversation grows up to half screen)
        if (ui.messages.isNotEmpty() || !compact) {
            Spacer(Modifier.height(6.dp))
            val listModifier = if (compact) {
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
            } else {
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
            }
            LazyColumn(
                state = listState,
                modifier = listModifier,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (ui.messages.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            SovervoxEmblem(active = ui.listening, sizeDp = 56)
                            Spacer(Modifier.height(14.dp))
                            Text(
                                "Private Voice & Screen Assistant",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Ask any OpenAI-compatible AI or local LLM, control Home Assistant, manage CalDAV/CardDAV calendars & tasks, notes, music, podcasts, maps, and confirmed calls/texts.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        }
                    }
                }
                items(ui.messages, key = { it.id }) { msg ->
                    ChatBubble(
                        item = msg,
                        onOpenUrl = { url ->
                            onUserInteraction()
                            controller.openExternalUrl(url)
                        },
                    )
                }
                // Mandatory confirmation card for Calls, SMS, and Message Replies. It belongs at
                // the END of the conversation, right under the instruction that triggered it.
                ui.pendingConfirmation?.let { card ->
                    item(key = "pending_confirmation") {
                        ConfirmationCard(
                            card = card,
                            onApprove = {
                                onUserInteraction()
                                controller.resolveConfirmation(true)
                            },
                            onCancel = {
                                onUserInteraction()
                                controller.resolveConfirmation(false)
                            },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Hide the overlay while taking/picking a photo so it never covers the camera shutter button!
        val dismissOverlay: () -> Unit = {
            if (compact) onClose?.invoke()
        }
        // Thumbnail preview of attached photo right above the chat box (like modern AI apps)
        ui.attachedPhoto?.let { bmp ->
            val img = remember(bmp) { bmp.asImageBitmap() }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.size(64.dp)) {
                    Image(
                        bitmap = img,
                        contentDescription = "Attached photo preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(12.dp)),
                    )
                    Surface(
                        onClick = {
                            onUserInteraction()
                            controller.removeAttachedPhoto()
                        },
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.72f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(3.dp)
                            .size(20.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove photo",
                                tint = Color.White,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
            }
        }
        // Composer + Attach Photo (inline popup anchored right above button) + Voice Output Toggle + Mic/Send button
        var attachMenuOpen by remember { mutableStateOf(false) }
        if (attachMenuOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = false,
                    onClick = {
                        attachMenuOpen = false
                        onUserInteraction()
                        // Launch FIRST, while the session is still shown: startAssistantActivity()
                        // refuses a hidden session and then falls back to a plain app-context launch.
                        // The in-overlay camera needs no hide at all.
                        val stayedInOverlay = compact && controller.requestCameraPhoto(fromOverlay = compact)
                        if (!ui.isDeviceLocked && !stayedInOverlay) dismissOverlay()
                    },
                    leadingIcon = { Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Take photo") },
                )
                FilterChip(
                    selected = false,
                    onClick = {
                        attachMenuOpen = false
                        onUserInteraction()
                        controller.requestGalleryPhoto(fromOverlay = compact)
                        // Hide only after the picker activity has been created (still-shown session).
                        if (!ui.isDeviceLocked) dismissOverlay()
                    },
                    leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Choose image") },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Symmetric composer geometry: a 48dp slot on BOTH sides holds the same 40dp circle,
            // with an identical 8dp gap to the text field, so the pixel spacing cannot drift.
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                IconButton(
                    onClick = {
                        onUserInteraction()
                        attachMenuOpen = !attachMenuOpen
                    },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (attachMenuOpen || ui.hasAttachedPhoto) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                ) {
                    Icon(
                        imageVector = Icons.Default.AddPhotoAlternate,
                        contentDescription = "Attach photo or take picture",
                        tint = if (attachMenuOpen || ui.hasAttachedPhoto) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    onUserInteraction()
                    draft = it
                },
                placeholder = { Text("Ask anything…") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (draft.isNotBlank()) {
                            onUserInteraction()
                            val toSend = draft
                            draft = ""
                            controller.sendText(toSend)
                        }
                    },
                ),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            // Inline mute / speak toggle (remembers last setting when unlocked; defaults to muted when locked)
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                IconButton(
                    onClick = {
                        onUserInteraction()
                        controller.toggleVoiceOutput()
                    },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (ui.voiceOutputEnabled) MaterialTheme.colorScheme.surfaceVariant
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        ),
                ) {
                    Icon(
                        imageVector = if (ui.voiceOutputEnabled) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                        contentDescription = if (ui.voiceOutputEnabled) "Mute spoken replies" else "Speak replies aloud",
                        tint = if (ui.voiceOutputEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (draft.isNotBlank()) {
                    IconButton(
                        onClick = {
                            onUserInteraction()
                            val toSend = draft
                            draft = ""
                            controller.sendText(toSend)
                        },
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    val activeStop = ui.listening || ui.busy || ui.speaking
                    IconButton(
                        onClick = {
                            onUserInteraction()
                            if (activeStop) controller.stopCurrent() else controller.startVoiceTurn()
                        },
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                if (ui.listening) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary,
                            ),
                    ) {
                        Icon(
                            if (activeStop) Icons.Default.Stop else Icons.Default.Mic,
                            contentDescription = if (activeStop) "Stop" else "Speak",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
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
                    imageVector = when (card.kind) {
                        ConfirmKind.CALL -> Icons.Default.Call
                        ConfirmKind.SECURITY_ACTION -> Icons.Default.Security
                        else -> Icons.Default.Sms
                    },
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
                    SelectionContainer {
                        Text(
                            body,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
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
private fun ChatBubble(
    item: ChatItem,
    onOpenUrl: (String) -> Unit,
) {
    val isUser = item.role == ChatRole.USER
    val bg = when (item.role) {
        ChatRole.USER -> MaterialTheme.colorScheme.primaryContainer
        ChatRole.ASSISTANT -> MaterialTheme.colorScheme.surfaceVariant
        ChatRole.TOOL_NOTE -> Color(0xFF0F2623)
        ChatRole.ERROR -> MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
    }
    val fg = when (item.role) {
        ChatRole.ERROR -> MaterialTheme.colorScheme.error
        ChatRole.TOOL_NOTE -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurface
    }
    val bubbleShape = if (isUser) {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp)
    } else {
        RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 6.dp, bottomEnd = 18.dp)
    }
    val linkColor = MaterialTheme.colorScheme.primary

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = bg,
            shape = bubbleShape,
            border = BorderStroke(
                1.dp,
                if (isUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                else MaterialTheme.colorScheme.outline.copy(alpha = 0.65f),
            ),
            modifier = Modifier.fillMaxWidth(if (isUser) 0.85f else 0.94f),
        ) {
            SelectionContainer {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                    item.photoPreview?.let { bmp ->
                        val img = remember(bmp) { bmp.asImageBitmap() }
                        Image(
                            bitmap = img,
                            contentDescription = "Sent photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 180.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                        Spacer(Modifier.height(6.dp))
                    }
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
                                linkColor = linkColor,
                                onOpenUrl = onOpenUrl,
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
}
