package app.voxa.assistant.system

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.LocationManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import app.voxa.assistant.integrations.GeoPlace
import java.util.Locale

/**
 * Native Android device actions:
 * - Google Clock alarms & timers (AlarmClock intents)
 * - Calls (ACTION_CALL after confirmation, emergency numbers always ACTION_DIAL)
 * - SMS (SmsManager after confirmation, or ACTION_SENDTO fallback)
 * - HERE WeGo routing (here.directions:// + geo: fallback)
 * - Flashlight, App launcher, Media playback
 */
object DeviceActions {
    fun isEmergencyNumber(ctx: Context, number: String): Boolean {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        val digits = number.filter { it.isDigit() }
        if (digits in setOf("911", "112", "999", "000", "110", "119")) return true
        return runCatching { tm?.isEmergencyNumber(number) == true }.getOrDefault(false)
    }

    fun placeCall(
        ctx: Context,
        phoneNumber: String,
        direct: Boolean,
        appId: String = "",
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val clean = phoneNumber.trim()
        require(clean.isNotEmpty()) { "Phone number is empty." }
        // Third-party app explicitly requested: no public call intent exists, so open its
        // conversation with the person and let the user tap that app's call button.
        val chatApp = ChatApps.byId(ctx, appId)
        if (chatApp != null && chatApp.kind == ChatApps.Kind.DEEP_LINK) {
            val intent = ChatApps.conversationIntent(ctx, chatApp, clean, null)
                ?: error("${chatApp.label} could not open a conversation.")
            launch(intent)
            return@runCatching "Opened ${chatApp.label} chat with $clean — tap the call button there."
        }
        val emergency = isEmergencyNumber(ctx, clean)
        val hasCallPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val action = if (direct && !emergency && hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action, Uri.fromParts("tel", clean, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launch(intent)
        if (action == Intent.ACTION_CALL) "Calling $clean." else "Opened dialer for $clean."
    }

    fun sendSms(
        ctx: Context,
        phoneNumber: String,
        message: String,
        direct: Boolean,
        appId: String = "",
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val clean = phoneNumber.trim()
        require(clean.isNotEmpty()) { "Phone number is empty." }
        require(message.isNotBlank()) { "SMS text is empty." }
        // Explicitly requested third-party app. SMS-capable apps get the draft as usual; deep-link
        // apps open the conversation and (when they have no text extra) the draft is copied to the
        // clipboard so it is one paste away instead of lost.
        val chatApp = ChatApps.byId(ctx, appId)
        if (chatApp != null) {
            val intent = ChatApps.conversationIntent(ctx, chatApp, clean, message)
                ?: error("${chatApp.label} could not open a conversation.")
            if (!ChatApps.supportsPrefill(chatApp)) {
                copyToClipboard(ctx, message)
            }
            launch(intent)
            return@runCatching if (ChatApps.supportsPrefill(chatApp)) {
                "Opened ${chatApp.label} with the text ready to send to $clean."
            } else {
                "Opened ${chatApp.label} chat with $clean — the message is copied, paste and send."
            }
        }
        val hasSmsPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        if (direct && hasSmsPerm) {
            val sms = ctx.getSystemService(SmsManager::class.java) ?: error("SmsManager unavailable.")
            val parts = sms.divideMessage(message)
            if (parts.size > 1) {
                sms.sendMultipartTextMessage(clean, null, parts, null, null)
            } else {
                sms.sendTextMessage(clean, null, message, null, null)
            }
            "Sent SMS to $clean."
        } else {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(clean)}"))
                .putExtra("sms_body", message)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            launch(intent)
            "Opened SMS app with draft to $clean."
        }
    }

    private fun copyToClipboard(ctx: Context, text: String) {
        runCatching {
            ctx.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText("Sovervox message", text))
        }
    }

    fun setAlarm(
        ctx: Context,
        hour: Int,
        minute: Int,
        label: String?,
        clockPackage: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        require(hour in 0..23 && minute in 0..59) { "Invalid alarm time $hour:$minute" }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (clockPackage.isNotBlank() && isInstalled(ctx, clockPackage)) setPackage(clockPackage)
        }
        launch(intent)
        val hhmm = String.format(Locale.US, "%02d:%02d", hour, minute)
        "Set alarm for $hhmm" + (label?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()) + "."
    }

    fun dismissAlarm(
        ctx: Context,
        hour: Int,
        minute: Int,
        clockPackage: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        require(hour in 0..23 && minute in 0..59) { "Invalid alarm time $hour:$minute" }
        val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM).apply {
            putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_TIME)
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (clockPackage.isNotBlank() && isInstalled(ctx, clockPackage)) setPackage(clockPackage)
        }
        launch(intent)
        String.format(Locale.US, "Asked Clock to dismiss %02d:%02d alarm.", hour, minute)
    }

    fun setTimer(
        ctx: Context,
        seconds: Int,
        label: String?,
        clockPackage: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        require(seconds > 0) { "Timer duration must be positive." }
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (clockPackage.isNotBlank() && isInstalled(ctx, clockPackage)) setPackage(clockPackage)
        }
        launch(intent)
        "Started timer for ${formatDuration(seconds)}" + (label?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()) + "."
    }

    /**
     * Opens HERE WeGo (or preferred maps app) directly to a route or geocoded pin.
     * Order of intents for HERE WeGo:
     * 1) here.directions://v1.0/mylocation/<lat>,<lon>,<name>?m=<d|w|pt|b>
     * 2) geo:<lat>,<lon>?q=<lat>,<lon>(<name>)
     * 3) geo:0,0?q=<query> (when geocoding wasn't possible)
     */
    fun openMaps(
        ctx: Context,
        destinationQuery: String,
        place: GeoPlace?,
        mode: String?,
        mapsPackage: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val pkg = mapsPackage.trim().takeIf { it.isNotEmpty() && isInstalled(ctx, it) }
        val modeCode = when (mode?.lowercase()) {
            "walking" -> "w"
            "transit" -> "pt"
            "bicycle" -> "b"
            else -> "d"
        }

        val candidates = buildList {
            if (place != null) {
                val latStr = String.format(Locale.US, "%.6f", place.lat)
                val lonStr = String.format(Locale.US, "%.6f", place.lon)
                val label = Uri.encode(destinationQuery.trim())
                if (pkg == "com.here.app.maps") {
                    add(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("here.directions://v1.0/mylocation/$latStr,$lonStr,$label?m=$modeCode"),
                        ).setPackage(pkg),
                    )
                }
                add(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("geo:$latStr,$lonStr?q=$latStr,$lonStr($label)"),
                    ).apply { pkg?.let(::setPackage) },
                )
            }
            add(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("geo:0,0?q=${Uri.encode(destinationQuery.trim())}"),
                ).apply { pkg?.let(::setPackage) },
            )
        }

        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(ctx.packageManager) != null) {
                launch(intent)
                val targetLabel = place?.displayName?.substringBefore(',') ?: destinationQuery
                return@runCatching "Opened maps for $targetLabel."
            }
        }
        error("No maps app available to handle directions.")
    }

    fun setFlashlight(ctx: Context, on: Boolean): Result<String> = runCatching {
        val cm = ctx.getSystemService(CameraManager::class.java) ?: error("CameraManager unavailable.")
        val camId = cm.cameraIdList.firstOrNull { id ->
            val chars = cm.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: error("No rear flashlight available.")
        cm.setTorchMode(camId, on)
        if (on) "Flashlight turned on." else "Flashlight turned off."
    }

    fun openApp(
        ctx: Context,
        query: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val q = query.trim().lowercase()
        val pm = ctx.packageManager

        // For generic category names ("calendar", "browser", "maps", "clock", "messages"), honor the user's
        // configured Android default app rather than arbitrarily picking whichever app happens to be named "Calendar".
        if (q == "calendar" || q == "my calendar") {
            val calIntent = Intent(Intent.ACTION_VIEW).apply {
                data = android.provider.CalendarContract.CONTENT_URI.buildUpon()
                    .appendPath("time")
                    .appendPath(System.currentTimeMillis().toString())
                    .build()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val resolved = pm.resolveActivity(calIntent, PackageManager.MATCH_DEFAULT_ONLY)
            val pkg = resolved?.activityInfo?.packageName
            if (pkg != null && pkg != "android" && pkg != ctx.packageName) {
                launch(calIntent)
                val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault("Calendar")
                return@runCatching "Opened $label."
            }
        }
        if (q == "browser" || q == "web browser") {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pkg = pm.resolveActivity(web, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            if (pkg != null && pkg != "android") {
                val launchWeb = pm.getLaunchIntentForPackage(pkg)
                if (launchWeb != null) {
                    launchWeb.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    launch(launchWeb)
                    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault("Browser")
                    return@runCatching "Opened $label."
                }
            }
        }

        val apps = pm.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PackageManager.MATCH_ALL,
        )
        val match = apps.firstOrNull { it.loadLabel(pm).toString().equals(q, ignoreCase = true) }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(q) }
            ?: error("Could not find an installed app matching '$query'.")
        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?: error("Cannot launch ${match.loadLabel(pm)}.")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        launch(launchIntent)
        "Opened ${match.loadLabel(pm)}."
    }

    fun mediaControl(ctx: Context, action: String): Result<String> = runCatching {
        val am = ctx.getSystemService(AudioManager::class.java) ?: error("AudioManager unavailable.")
        val key = when (action.lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        "Sent media command: $action."
    }

    fun setDoNotDisturb(
        ctx: Context,
        enabled: Boolean,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java) ?: error("NotificationManager unavailable.")
        if (!nm.isNotificationPolicyAccessGranted) {
            launch(Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return@runCatching "Opened Do Not Disturb access settings — grant access to Voxa, then try again."
        }
        nm.setInterruptionFilter(
            if (enabled) android.app.NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else android.app.NotificationManager.INTERRUPTION_FILTER_ALL,
        )
        if (enabled) "Do Not Disturb turned on." else "Do Not Disturb turned off."
    }

    fun setVolume(ctx: Context, streamName: String, percent: Int): Result<String> = runCatching {
        val am = ctx.getSystemService(AudioManager::class.java) ?: error("AudioManager unavailable.")
        val stream = when (streamName.lowercase()) {
            "ring", "ringer" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification", "notifications" -> AudioManager.STREAM_NOTIFICATION
            "call", "voice" -> AudioManager.STREAM_VOICE_CALL
            else -> AudioManager.STREAM_MUSIC
        }
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val clampedPct = percent.coerceIn(0, 100)
        val level = ((clampedPct / 100f) * max).toInt().coerceIn(0, max)
        am.setStreamVolume(stream, level, AudioManager.FLAG_SHOW_UI)
        "Set ${streamName.lowercase()} volume to $clampedPct%."
    }

    fun openSystemPanel(
        ctx: Context,
        panel: String,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val action = when (panel.lowercase()) {
            "wifi", "internet" -> android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            "bluetooth" -> android.provider.Settings.ACTION_BLUETOOTH_SETTINGS
            "volume", "sound" -> android.provider.Settings.Panel.ACTION_VOLUME
            "brightness", "display" -> android.provider.Settings.ACTION_DISPLAY_SETTINGS
            else -> android.provider.Settings.ACTION_SETTINGS
        }
        launch(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "Opened $panel settings."
    }

    fun draftEmail(
        ctx: Context,
        toEmail: String,
        subject: String?,
        body: String?,
        launch: (Intent) -> Unit = { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ): Result<String> = runCatching {
        val email = toEmail.trim()
        require(email.contains("@")) { "Invalid email address: $toEmail" }
        val uri = Uri.parse("mailto:${Uri.encode(email)}")
        val intent = Intent(Intent.ACTION_SENDTO, uri).apply {
            if (!subject.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, subject.trim())
            if (!body.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, body.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launch(intent)
        "Opened email draft to $email."
    }

    fun coarseLocation(ctx: Context): Pair<Double, Double>? {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return null
        }
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val providers = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        for (p in providers) {
            val loc = runCatching { lm.getLastKnownLocation(p) }.getOrNull()
            if (loc != null) return loc.latitude to loc.longitude
        }
        return null
    }

    private fun isInstalled(ctx: Context, pkg: String): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    private fun formatDuration(seconds: Int): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return buildList {
            if (h > 0) add("${h}h")
            if (m > 0) add("${m}m")
            if (s > 0 || isEmpty()) add("${s}s")
        }.joinToString(" ")
    }
}
