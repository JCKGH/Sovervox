package app.sovervox.assistant.system

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Optional third-party messaging / calling apps.
 *
 * The default for calls and texts always stays the system dialer and the default SMS app. These
 * entries exist so the user can explicitly say "text Ana on Signal" or "call her on OpenBubbles",
 * and so a reply can be routed back to the app a message arrived from.
 *
 * Only public entry points are used: apps without a phone-call intent simply open the conversation
 * with that person (the user taps the call button inside the app). Apps that support a pre-filled
 * text do so; for the others the draft is copied to the clipboard by [DeviceActions] so it can be
 * pasted in one tap.
 */
object ChatApps {
    enum class Kind { SMS_CAPABLE, DEEP_LINK }

    data class ChatApp(
        val id: String,
        val label: String,
        val packageName: String,
        val kind: Kind,
        val prefill: Boolean = false,
        /** Builds a conversation deep link; [body] is only non-null when the app supports prefill. */
        val link: ((number: String, body: String?) -> Uri)? = null,
    )

    // Packages are stable public identifiers (Signal/Molly, OpenBubbles, WhatsApp & Business, Telegram).
    private val KNOWN = listOf(
        ChatApp("signal", "Signal", "org.thoughtcrime.securesms", Kind.DEEP_LINK) { number, _ ->
            Uri.parse("sgnl://signal.me/#p/${linkNumber(number)}")
        },
        ChatApp("openbubbles", "OpenBubbles", "com.openbubbles.messaging", Kind.DEEP_LINK, prefill = true) { number, body ->
            if (body.isNullOrBlank()) {
                Uri.parse("imessage://${linkNumber(number)}")
            } else {
                Uri.parse("imessage://${linkNumber(number)}?body=${Uri.encode(body)}")
            }
        },
        ChatApp("whatsapp", "WhatsApp", "com.whatsapp", Kind.DEEP_LINK, prefill = true) { number, body ->
            val digits = digits(number)
            if (body.isNullOrBlank()) {
                Uri.parse("https://wa.me/$digits")
            } else {
                Uri.parse("https://wa.me/$digits?text=${Uri.encode(body)}")
            }
        },
        ChatApp("whatsapp_business", "WhatsApp Business", "com.whatsapp.w4b", Kind.DEEP_LINK, prefill = true) { number, body ->
            val digits = digits(number)
            if (body.isNullOrBlank()) {
                Uri.parse("https://wa.me/$digits")
            } else {
                Uri.parse("https://wa.me/$digits?text=${Uri.encode(body)}")
            }
        },
        ChatApp("telegram", "Telegram", "org.telegram.messenger", Kind.DEEP_LINK) { number, _ ->
            Uri.parse("tg://resolve?phone=${digits(number)}")
        },
        // Any app that registers ACTION_SENDTO + smsto: (e.g. Google Messages) is treated as an
        // SMS-capable target and receives the standard smsto: intent with the exact package.
        ChatApp("google_messages", "Google Messages", "com.google.android.apps.messaging", Kind.SMS_CAPABLE),
        ChatApp("cheogram", "Cheogram", "com.cheogram.android", Kind.SMS_CAPABLE),
    )

    private val byId = KNOWN.associateBy { it.id }

    fun installed(ctx: Context): List<ChatApp> = KNOWN.filter { isInstalled(ctx, it.packageName) }

    fun byId(ctx: Context, id: String?): ChatApp? {
        val key = id?.trim()?.lowercase()?.replace("-", "_")?.replace(" ", "_").orEmpty()
        if (key.isEmpty() || key == "default" || key == "system" || key == "system_default") return null
        val app = byId[key] ?: return null
        return app.takeIf { isInstalled(ctx, it.packageName) }
    }

    fun isInstalled(ctx: Context, pkg: String): Boolean =
        runCatching { ctx.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    /** Id lookup without an install check (unit tests / documentation). */
    internal fun spec(id: String): ChatApp? = byId[id]

    /**
     * Intent that opens a conversation in [app]. Returns null when the app is not installed or,
     * for SMS-capable apps, does not actually register a `smsto:` handler.
     */
    fun conversationIntent(ctx: Context, app: ChatApp, number: String, body: String?): Intent? {
        if (!isInstalled(ctx, app.packageName)) return null
        if (app.kind == Kind.SMS_CAPABLE) {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number.trim())}"))
                .putExtra("sms_body", body.orEmpty())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .setPackage(app.packageName)
            val resolvable = runCatching {
                ctx.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
            }.getOrDefault(false)
            return intent.takeIf { resolvable }
        }
        val uri = app.link?.invoke(number.trim(), body) ?: return null
        return Intent(Intent.ACTION_VIEW, uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .setPackage(app.packageName)
    }

    /** True when the user's draft reaches the app by itself; otherwise callers copy it to the clipboard. */
    fun supportsPrefill(app: ChatApp): Boolean = app.prefill || app.kind == Kind.SMS_CAPABLE

    /** International number for deep links: keeps a leading `+` and the digits. */
    private fun linkNumber(number: String): String {
        val clean = number.trim()
        return if (clean.startsWith("+")) clean.filter { it.isDigit() || it == '+' } else clean.filter { it.isDigit() }
    }

    private fun digits(number: String): String = number.filter { it.isDigit() }
}
