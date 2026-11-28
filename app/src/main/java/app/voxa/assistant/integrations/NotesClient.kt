package app.voxa.assistant.integrations

import android.content.Context
import android.content.Intent
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

data class NoteItem(
    val id: String,
    val title: String,
    val body: String,
    val source: String,
)

enum class NotesBackend(val id: String, val label: String) {
    JOPLIN_SERVER("joplin_server", "Joplin Server (REST Sync API)"),
    JOPLIN_APP_SHARE("joplin_app", "Joplin Android App (Share / Quick Capture)"),
    NEXTCLOUD_NOTES("nextcloud_notes", "Nextcloud Notes (API)"),
    LOCAL_ENCRYPTED("local", "Local On-Device Notes (Private)"),
    ;

    companion object {
        fun of(id: String?): NotesBackend = entries.firstOrNull { it.id == id } ?: JOPLIN_SERVER
    }
}

/**
 * Multi-backend notes client supporting:
 * 1) Joplin Server (self-hosted REST API `/api/sessions` + `/api/items/root:/...` raw Joplin format)
 * 2) Joplin Android App (`net.cozic.joplin` via ACTION_SEND when E2EE is enabled on Joplin Server)
 * 3) Nextcloud Notes REST API (`/index.php/apps/notes/api/v1/notes`)
 * 4) Private local on-device JSON notes stored inside app-private storage (never backed up)
 */
class NotesClient(
    private val http: OkHttpClient,
) {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val OCTET_MEDIA = "application/octet-stream".toMediaType()
        private val ISO_UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    }

    // ---- Joplin Server ----

    fun testJoplinServer(baseUrl: String, email: String, password: String): Result<String> = runCatching {
        val sessionId = joplinLogin(baseUrl, email, password)
        val folders = joplinListFolders(baseUrl, sessionId)
        "Connected to Joplin Server (${folders.size} item(s) visible in sync root)."
    }

    fun addJoplinNote(
        baseUrl: String,
        email: String,
        password: String,
        title: String,
        body: String,
        notebookName: String? = null,
    ): Result<String> = runCatching {
        val sessionId = joplinLogin(baseUrl, email, password)
        val parentId = if (!notebookName.isNullOrBlank()) {
            joplinFindFolderId(baseUrl, sessionId, notebookName) ?: ""
        } else {
            joplinFindFirstFolderId(baseUrl, sessionId) ?: ""
        }
        val noteId = UUID.randomUUID().toString().replace("-", "").lowercase()
        val nowIso = ISO_UTC.format(Instant.now())
        val raw = buildJoplinNotePayload(noteId, title.trim(), body.trim(), parentId, nowIso)
        val url = "${baseUrl.trim().trimEnd('/')}/api/items/root:/$noteId.md:/content"
        val req = Request.Builder()
            .url(url)
            .put(raw.toByteArray(Charsets.UTF_8).toRequestBody(OCTET_MEDIA))
            .header("X-API-AUTH", sessionId)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Joplin Server PUT failed: HTTP ${resp.code}")
        }
        "Saved note '${title.trim()}' to Joplin Server (syncs to your Joplin apps)."
    }

    fun searchJoplinNotes(
        baseUrl: String,
        email: String,
        password: String,
        query: String?,
        limit: Int = 10,
    ): Result<List<NoteItem>> = runCatching {
        val sessionId = joplinLogin(baseUrl, email, password)
        val items = joplinListRootMdItems(baseUrl, sessionId, maxItems = 60)
        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val results = mutableListOf<NoteItem>()
        for (name in items) {
            val content = joplinGetItemContent(baseUrl, sessionId, name) ?: continue
            val parsed = parseJoplinNote(content) ?: continue
            if (parsed.second == "encryption_applied") continue
            if (q == null || parsed.first.lowercase().contains(q) || parsed.second.lowercase().contains(q)) {
                results += NoteItem(name.removeSuffix(".md"), parsed.first, parsed.second.take(400), "Joplin")
                if (results.size >= limit) break
            }
        }
        results
    }

    private fun joplinLogin(baseUrl: String, email: String, password: String): String {
        val url = "${baseUrl.trim().trimEnd('/')}/api/sessions"
        val payload = JSONObject().put("email", email.trim()).put("password", password).toString()
        val req = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Joplin login failed: HTTP ${resp.code}")
            val id = JSONObject(text).optString("id")
            require(id.isNotBlank()) { "Joplin session response missing id" }
            return id
        }
    }

    private fun joplinListFolders(baseUrl: String, sessionId: String): List<String> =
        joplinListRootMdItems(baseUrl, sessionId, maxItems = 100)

    private fun joplinListRootMdItems(baseUrl: String, sessionId: String, maxItems: Int): List<String> {
        val url = "${baseUrl.trim().trimEnd('/')}/api/items/root:/children?limit=$maxItems"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("X-API-AUTH", sessionId)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Joplin list failed: HTTP ${resp.code}")
            val arr = JSONObject(text).optJSONArray("items") ?: JSONArray()
            return buildList {
                for (i in 0 until arr.length()) {
                    val name = arr.getJSONObject(i).optString("name")
                    if (name.endsWith(".md") && !name.startsWith("info") && name.length >= 35) {
                        add(name)
                    }
                }
            }
        }
    }

    private fun joplinGetItemContent(baseUrl: String, sessionId: String, name: String): String? {
        val url = "${baseUrl.trim().trimEnd('/')}/api/items/root:/$name:/content"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("X-API-AUTH", sessionId)
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull()
    }

    private fun joplinFindFolderId(baseUrl: String, sessionId: String, notebookName: String): String? {
        val q = notebookName.trim().lowercase()
        for (name in joplinListRootMdItems(baseUrl, sessionId, maxItems = 80)) {
            val raw = joplinGetItemContent(baseUrl, sessionId, name) ?: continue
            if (raw.contains("type_: 2")) {
                val title = raw.lineSequence().firstOrNull()?.trim().orEmpty()
                if (title.lowercase() == q || title.lowercase().contains(q)) {
                    return name.removeSuffix(".md")
                }
            }
        }
        return null
    }

    private fun joplinFindFirstFolderId(baseUrl: String, sessionId: String): String? {
        for (name in joplinListRootMdItems(baseUrl, sessionId, maxItems = 40)) {
            val raw = joplinGetItemContent(baseUrl, sessionId, name) ?: continue
            if (raw.contains("type_: 2")) {
                return name.removeSuffix(".md")
            }
        }
        return null
    }

    internal fun buildJoplinNotePayload(
        id: String,
        title: String,
        body: String,
        parentId: String,
        nowIso: String,
    ): String = buildString {
        append(title.ifBlank { "Quick Note" })
        append("\n\n")
        append(body)
        append("\n\n")
        append("id: $id\n")
        append("parent_id: $parentId\n")
        append("created_time: $nowIso\n")
        append("updated_time: $nowIso\n")
        append("is_conflict: 0\n")
        append("latitude: 0.00000000\n")
        append("longitude: 0.00000000\n")
        append("altitude: 0.0000\n")
        append("author: \n")
        append("source_url: \n")
        append("is_todo: 0\n")
        append("todo_due: 0\n")
        append("todo_completed: 0\n")
        append("source: voxa-assistant\n")
        append("source_application: app.voxa.assistant\n")
        append("application_data: \n")
        append("order: 0\n")
        append("user_created_time: $nowIso\n")
        append("user_updated_time: $nowIso\n")
        append("encryption_cipher_text: \n")
        append("encryption_applied: 0\n")
        append("markup_language: 1\n")
        append("is_shared: 0\n")
        append("share_id: \n")
        append("conflict_original_id: \n")
        append("master_key_id: \n")
        append("user_data: \n")
        append("type_: 1\n")
    }

    internal fun parseJoplinNote(raw: String): Pair<String, String>? {
        val lines = raw.replace("\r\n", "\n").lines()
        if (lines.isEmpty()) return null
        val metaStart = lines.indexOfLast { it.startsWith("id: ") }
        if (metaStart < 0) return null
        val metaLines = lines.subList(metaStart, lines.size)
        val isNote = metaLines.any { it.trim() == "type_: 1" }
        if (!isNote) return null
        if (metaLines.any { it.trim() == "encryption_applied: 1" }) {
            return lines.first().trim() to "encryption_applied"
        }
        val title = lines.first().trim()
        val body = if (metaStart > 1) lines.subList(1, metaStart).joinToString("\n").trim() else ""
        return title to body
    }

    // ---- Joplin Android App Quick Share (works even when Joplin E2EE is enabled) ----

    fun sendToJoplinApp(
        ctx: Context,
        title: String,
        body: String,
        launch: (Intent) -> Unit,
    ): Result<String> = runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage("net.cozic.joplin")
            putExtra(Intent.EXTRA_SUBJECT, title.trim())
            putExtra(Intent.EXTRA_TEXT, if (body.isBlank()) title.trim() else "${title.trim()}\n\n${body.trim()}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        launch(intent)
        "Sent note '${title.trim()}' to Joplin app."
    }

    // ---- Nextcloud Notes API ----

    fun testNextcloudNotes(baseUrl: String, username: String, appPassword: String): Result<String> = runCatching {
        val notes = listNextcloudNotes(baseUrl, username, appPassword, query = null, limit = 5).getOrThrow()
        "Nextcloud Notes OK (${notes.size} recent note(s))."
    }

    fun listNextcloudNotes(
        baseUrl: String,
        username: String,
        appPassword: String,
        query: String?,
        limit: Int = 10,
    ): Result<List<NoteItem>> = runCatching {
        val url = "${baseUrl.trim().trimEnd('/')}/index.php/apps/notes/api/v1/notes"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", okhttp3.Credentials.basic(username.trim(), appPassword))
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Nextcloud Notes HTTP ${resp.code}")
            val arr = JSONArray(text)
            val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val title = o.optString("title")
                    val body = o.optString("content")
                    if (q == null || title.lowercase().contains(q) || body.lowercase().contains(q)) {
                        add(NoteItem(o.optLong("id").toString(), title, body.take(400), "Nextcloud Notes"))
                        if (size >= limit) break
                    }
                }
            }
        }
    }

    fun addNextcloudNote(
        baseUrl: String,
        username: String,
        appPassword: String,
        title: String,
        body: String,
        category: String? = null,
    ): Result<String> = runCatching {
        val url = "${baseUrl.trim().trimEnd('/')}/index.php/apps/notes/api/v1/notes"
        val payload = JSONObject().apply {
            put("title", title.trim())
            put("content", "# ${title.trim()}\n\n${body.trim()}")
            if (!category.isNullOrBlank()) put("category", category.trim())
        }
        val req = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .header("Authorization", okhttp3.Credentials.basic(username.trim(), appPassword))
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Nextcloud Notes HTTP ${resp.code}")
        }
        "Saved note '${title.trim()}' to Nextcloud Notes."
    }

    // ---- Local On-Device Private Notes ----

    private fun localFile(ctx: Context): File = File(ctx.filesDir, "voxa_local_notes.json")

    fun addLocalNote(ctx: Context, title: String, body: String): Result<String> = runCatching {
        val f = localFile(ctx)
        val arr = if (f.isFile) runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray()) else JSONArray()
        arr.put(
            JSONObject()
                .put("id", UUID.randomUUID().toString().take(8))
                .put("title", title.trim())
                .put("body", body.trim())
                .put("updated_at", System.currentTimeMillis()),
        )
        f.writeText(arr.toString())
        "Saved local note '${title.trim()}'."
    }

    fun searchLocalNotes(ctx: Context, query: String?, limit: Int = 10): List<NoteItem> {
        val f = localFile(ctx)
        if (!f.isFile) return emptyList()
        val arr = runCatching { JSONArray(f.readText()) }.getOrDefault(JSONArray())
        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val out = mutableListOf<NoteItem>()
        for (i in arr.length() - 1 downTo 0) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title")
            val body = o.optString("body")
            if (q == null || title.lowercase().contains(q) || body.lowercase().contains(q)) {
                out += NoteItem(o.optString("id"), title, body.take(400), "Local")
                if (out.size >= limit) break
            }
        }
        return out
    }
}
