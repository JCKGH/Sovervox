package app.sovervox.assistant.system

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

data class IncomingMessageItem(
    val key: String,
    val appName: String,
    val packageName: String,
    val sender: String,
    val text: String,
    val timestampMs: Long,
    val canReply: Boolean,
)

private data class ReplyHandle(
    val pendingIntent: PendingIntent,
    val remoteInputs: Array<RemoteInput>,
    val resultKey: String,
)

/**
 * Privacy-first in-memory notification buffer for incoming messages (SMS, Signal, etc.).
 * Nothing is written to disk or sent off-device until the user explicitly asks to read messages.
 */
object MessageBuffer {
    private const val MAX_ITEMS = 30
    private val items = ConcurrentHashMap<String, IncomingMessageItem>()
    private val replyHandles = ConcurrentHashMap<String, ReplyHandle>()

    @Volatile
    var connected: Boolean = false
        internal set

    fun isEnabled(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
        val cn = ComponentName(ctx, SovervoxNotificationListener::class.java).flattenToString()
        return enabled.contains(cn)
    }

    internal fun ingest(ctx: Context, sbn: StatusBarNotification) {
        if (sbn.packageName == ctx.packageName) return
        val n = sbn.notification ?: return
        val isMsg = n.category == Notification.CATEGORY_MESSAGE || findReplyHandle(n) != null
        if (!isMsg) return

        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: return
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            ?: return
        if (text.isBlank()) return

        val appName = runCatching {
            val ai = ctx.packageManager.getApplicationInfo(sbn.packageName, 0)
            ctx.packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(sbn.packageName)

        val handle = findReplyHandle(n)
        if (handle != null) {
            replyHandles[sbn.key] = handle
        } else {
            replyHandles.remove(sbn.key)
        }

        items[sbn.key] = IncomingMessageItem(
            key = sbn.key,
            appName = appName,
            packageName = sbn.packageName,
            sender = title.trim(),
            text = text.trim().take(600),
            timestampMs = sbn.postTime,
            canReply = handle != null,
        )

        if (items.size > MAX_ITEMS) {
            val oldest = items.values.sortedBy { it.timestampMs }.take(items.size - MAX_ITEMS)
            oldest.forEach {
                items.remove(it.key)
                replyHandles.remove(it.key)
            }
        }
    }

    internal fun remove(key: String) {
        items.remove(key)
        replyHandles.remove(key)
    }

    internal fun clear() {
        items.clear()
        replyHandles.clear()
    }

    fun listRecent(senderFilter: String? = null): List<IncomingMessageItem> {
        val f = senderFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        return items.values
            .filter { f == null || it.sender.lowercase().contains(f) || it.appName.lowercase().contains(f) }
            .sortedByDescending { it.timestampMs }
            .take(10)
    }

    fun get(key: String): IncomingMessageItem? = items[key]

    fun sendReply(ctx: Context, key: String, replyText: String): Result<String> = runCatching {
        val item = items[key] ?: error("Message is no longer active.")
        val handle = replyHandles[key] ?: error("That notification does not support inline reply.")
        val fill = Intent()
        val bundle = Bundle().apply { putCharSequence(handle.resultKey, replyText) }
        RemoteInput.addResultsToIntent(handle.remoteInputs, fill, bundle)
        RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT)
        handle.pendingIntent.send(ctx, 0, fill)
        "Replied to ${item.sender} via ${item.appName}."
    }

    private fun findReplyHandle(n: Notification): ReplyHandle? {
        val actions = n.actions ?: return null
        for (a in actions) {
            val inputs = a.remoteInputs ?: continue
            val free = inputs.firstOrNull { it.allowFreeFormInput } ?: continue
            val pi = a.actionIntent ?: continue
            return ReplyHandle(pi, inputs, free.resultKey)
        }
        return null
    }
}

class SovervoxNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        MessageBuffer.connected = true
        runCatching {
            activeNotifications?.forEach { MessageBuffer.ingest(applicationContext, it) }
        }
    }

    override fun onListenerDisconnected() {
        MessageBuffer.connected = false
        MessageBuffer.clear()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) MessageBuffer.ingest(applicationContext, sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) MessageBuffer.remove(sbn.key)
    }
}
