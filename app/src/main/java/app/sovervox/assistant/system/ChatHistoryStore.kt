package app.sovervox.assistant.system

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persisted conversation log, opt-in via Settings (off by default).
 *
 * One JSON file per conversation under filesDir/chat_history. Only text is stored: photos and
 * screen captures are transient. Retention is enforced on every write.
 */
object ChatHistoryStore {
    private const val DIR = "chat_history"
    private const val MAX_MESSAGES_PER_CHAT = 400

    data class Entry(val role: String, val text: String, val at: Long)

    data class Conversation(
        val id: String,
        val startedAt: Long,
        val updatedAt: Long,
        val title: String,
        val messages: List<Entry>,
    )

    fun isEnabled(ctx: Context) = app.sovervox.assistant.config.ConfigStore.load(ctx).keepChatHistory

    fun startConversation(ctx: Context): String {
        val id = UUID.randomUUID().toString()
        write(ctx, Conversation(id, System.currentTimeMillis(), System.currentTimeMillis(), "", emptyList()))
        return id
    }

    fun append(ctx: Context, conversationId: String, role: String, text: String): String {
        val clean = text.trim()
        if (clean.isEmpty()) return conversationId
        val now = System.currentTimeMillis()
        val existing = read(ctx, conversationId)
        val title = existing?.title?.takeIf { it.isNotBlank() }
            ?: if (role == "user") clean.take(70) else "New chat"
        val messages = (existing?.messages.orEmpty() + Entry(role, clean, now)).takeLast(MAX_MESSAGES_PER_CHAT)
        write(ctx, Conversation(conversationId, existing?.startedAt ?: now, now, title, messages))
        prune(ctx)
        return conversationId
    }

    fun list(ctx: Context): List<Conversation> {
        val dir = dir(ctx)
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty()
            .mapNotNull { readFile(it) }
            .filter { it.messages.isNotEmpty() }
            .sortedByDescending { it.updatedAt }
    }

    fun get(ctx: Context, id: String): Conversation? = read(ctx, id)

    fun delete(ctx: Context, id: String) {
        runCatching { file(ctx, id).delete() }
    }

    fun prune(ctx: Context) {
        val days = app.sovervox.assistant.config.ConfigStore.load(ctx).chatHistoryRetentionDays.coerceIn(1, 30)
        val cutoff = System.currentTimeMillis() - days * 86_400_000L
        dir(ctx).listFiles().orEmpty().forEach { f ->
            val conv = readFile(f) ?: return@forEach
            if (conv.updatedAt < cutoff) runCatching { f.delete() }
        }
    }

    fun clearAll(ctx: Context) {
        dir(ctx).listFiles().orEmpty().forEach { runCatching { it.delete() } }
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, DIR).apply { if (!isDirectory) mkdirs() }

    private fun file(ctx: Context, id: String): File {
        val safeId = id.replace(Regex("[^a-zA-Z0-9_-]"), "").ifEmpty { "invalid" }
        return File(dir(ctx), "$safeId.json")
    }

    private fun read(ctx: Context, id: String): Conversation? = readFile(file(ctx, id))

    private fun readFile(f: File): Conversation? = runCatching {
        if (!f.isFile) return null
        val o = JSONObject(f.readText())
        val arr = o.optJSONArray("messages") ?: JSONArray()
        val messages = (0 until arr.length()).mapNotNull { i ->
            val m = arr.optJSONObject(i) ?: return@mapNotNull null
            val text = m.optString("text")
            if (text.isBlank()) null else Entry(m.optString("role", "user"), text, m.optLong("at"))
        }
        Conversation(
            id = o.optString("id", f.nameWithoutExtension),
            startedAt = o.optLong("startedAt"),
            updatedAt = o.optLong("updatedAt"),
            title = o.optString("title"),
            messages = messages,
        )
    }.getOrNull()

    private fun write(ctx: Context, conv: Conversation) {
        runCatching {
            val arr = JSONArray()
            conv.messages.forEach {
                arr.put(JSONObject().put("role", it.role).put("text", it.text).put("at", it.at))
            }
            val json = JSONObject()
                .put("id", conv.id)
                .put("startedAt", conv.startedAt)
                .put("updatedAt", conv.updatedAt)
                .put("title", conv.title)
                .put("messages", arr)
            file(ctx, conv.id).writeText(json.toString())
        }
    }
}
