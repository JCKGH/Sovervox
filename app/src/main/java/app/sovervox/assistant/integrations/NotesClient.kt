package app.sovervox.assistant.integrations

import android.content.Context
import android.content.Intent
import app.sovervox.assistant.config.ConfigStore
import app.sovervox.assistant.config.SecretStore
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

    // ---- Joplin Server (Plaintext + End-to-End Encrypted JED01 StringV1) ----

    fun testJoplinServer(
        baseUrl: String,
        email: String,
        password: String,
        masterPassword: String? = null,
    ): Result<String> = runCatching {
        val sessionId = joplinLogin(baseUrl, email, password)
        val infoJson = joplinGetItemContent(baseUrl, sessionId, "info.json")
        val mkRecord = infoJson?.let { JoplinE2ee.parseActiveMasterKey(it) }
        val folders = joplinListFolders(baseUrl, sessionId)
        if (mkRecord != null) {
            if (!masterPassword.isNullOrBlank()) {
                JoplinE2ee.decryptMasterKey(mkRecord, masterPassword)
                "Connected to Joplin Server with E2EE unlocked (method ${mkRecord.encryptionMethod}; ${folders.size} sync item(s)). Encrypted read & write ready."
            } else {
                "Connected to Joplin Server (${folders.size} item(s)), E2EE detected (master key ${mkRecord.id.take(8)}…). Enter your Joplin E2EE Master Password below to enable encrypted read & write."
            }
        } else {
            "Connected to Joplin Server (${folders.size} item(s), plaintext sync)."
        }
    }

    fun addJoplinNote(
        baseUrl: String,
        email: String,
        password: String,
        title: String,
        body: String,
        notebookName: String? = null,
        masterPassword: String? = null,
    ): Result<String> = runCatching {
        val sessionId = joplinLogin(baseUrl, email, password)
        val infoJson = joplinGetItemContent(baseUrl, sessionId, "info.json")
        val mkRecord = infoJson?.let { JoplinE2ee.parseActiveMasterKey(it) }
        val decryptedMasterKey = if (mkRecord != null) {
            require(!masterPassword.isNullOrBlank()) {
                "Your Joplin server uses End-to-End Encryption. Add your Joplin E2EE Master Password in Settings (Notes) so Sovervox can encrypt notes before uploading."
            }
            JoplinE2ee.decryptMasterKey(mkRecord, masterPassword)
        } else {
            null
        }

        val parentId = if (!notebookName.isNullOrBlank()) {
            joplinFindFolderId(baseUrl, sessionId, notebookName, decryptedMasterKey)
                ?: joplinFindFirstFolderId(baseUrl, sessionId) ?: ""
        } else {
            joplinFindFirstFolderId(baseUrl, sessionId) ?: ""
        }
        val noteId = UUID.randomUUID().toString().replace("-", "").lowercase()
        val nowIso = ISO_UTC.format(Instant.now())
        val plainRaw = buildJoplinNotePayload(noteId, title.trim(), body.trim(), parentId, nowIso)
        val uploadPayload = if (mkRecord != null && decryptedMasterKey != null) {
            val cipherText = JoplinE2ee.encryptStringV1(plainRaw, mkRecord.id, decryptedMasterKey)
            buildEncryptedJoplinNoteEnvelope(noteId, parentId, nowIso, cipherText)
        } else {
            plainRaw
        }
        val url = "${baseUrl.trim().trimEnd('/')}/api/items/root:/$noteId.md:/content"
        val req = Request.Builder()
            .url(url)
            .put(uploadPayload.toByteArray(Charsets.UTF_8).toRequestBody(OCTET_MEDIA))
            .header("X-API-AUTH", sessionId)
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                val bodyText = resp.body?.string().orEmpty()
                // Server error bodies can echo request content; keep them out of release logcat.
                if (app.sovervox.assistant.BuildConfig.DEBUG) {
                    android.util.Log.w(
                        "SovervoxNotes",
                        "Joplin PUT $url failed: HTTP ${resp.code} e2ee=${mkRecord != null} parentId='$parentId' bytes=${uploadPayload.length} body=${bodyText.take(600)}",
                    )
                }
                val msg = runCatching { JSONObject(bodyText).optString("error") }.getOrNull().orEmpty()
                error("Joplin Server PUT failed: HTTP ${resp.code}${if (msg.isNotBlank()) " ($msg)" else ""}")
            }
        }
        val encTag = if (mkRecord != null) " (E2EE encrypted)" else ""
        "Saved note '${title.trim()}' to Joplin Server$encTag."
    }

    fun searchJoplinNotes(
        baseUrl: String,
        email: String,
        password: String,
        query: String?,
        limit: Int = 10,
        masterPassword: String? = null,
    ): Result<List<NoteItem>> = runCatching {
        val sessionId = joplinLogin(baseUrl, email, password)
        val infoJson = joplinGetItemContent(baseUrl, sessionId, "info.json")
        val mkRecord = infoJson?.let { JoplinE2ee.parseActiveMasterKey(it) }
        val decryptedMasterKey = if (mkRecord != null && !masterPassword.isNullOrBlank()) {
            runCatching { JoplinE2ee.decryptMasterKey(mkRecord, masterPassword) }.getOrNull()
        } else {
            null
        }
        val items = joplinListRootMdItems(baseUrl, sessionId, maxItems = 60)
        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val results = mutableListOf<NoteItem>()
        for (name in items) {
            val content = joplinGetItemContent(baseUrl, sessionId, name) ?: continue
            val parsed = parseJoplinNote(content, decryptedMasterKey) ?: continue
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
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("error") }.getOrNull().orEmpty()
                error("Joplin login failed: HTTP ${resp.code}${if (msg.isNotBlank()) " ($msg)" else ""}")
            }
            val id = JSONObject(text).optString("id")
            require(id.isNotBlank()) { "Joplin session response missing id" }
            return id
        }
    }

    private fun joplinListFolders(baseUrl: String, sessionId: String): List<String> =
        joplinListRootMdItems(baseUrl, sessionId, maxItems = 100)

    private fun joplinListRootMdItems(baseUrl: String, sessionId: String, maxItems: Int): List<String> {
        val url = "${baseUrl.trim().trimEnd('/')}/api/items/root:/:/children?limit=$maxItems"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("X-API-AUTH", sessionId)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = runCatching { JSONObject(text).optString("error") }.getOrNull().orEmpty()
                error("Joplin list failed: HTTP ${resp.code}${if (msg.isNotBlank()) " ($msg)" else ""}")
            }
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

    private fun joplinFindFolderId(
        baseUrl: String,
        sessionId: String,
        notebookName: String,
        decryptedMasterKey: String? = null,
    ): String? {
        val q = notebookName.trim().lowercase()
        for (name in joplinListRootMdItems(baseUrl, sessionId, maxItems = 80)) {
            val raw = joplinGetItemContent(baseUrl, sessionId, name) ?: continue
            if (!raw.contains("type_: 2")) continue
            val decoded = decryptIfNeeded(raw, decryptedMasterKey) ?: raw
            val title = decoded.lineSequence().firstOrNull()?.trim().orEmpty()
            if (title.lowercase() == q || title.lowercase().contains(q)) {
                return name.removeSuffix(".md")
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

    private fun decryptIfNeeded(raw: String, decryptedMasterKey: String?): String? {
        val lines = raw.replace("\r\n", "\n").lines()
        val metaStart = lines.indexOfLast { it.startsWith("id: ") }
        if (metaStart < 0) return null
        val meta = lines.subList(metaStart, lines.size)
        if (meta.none { it.trim() == "encryption_applied: 1" }) return raw
        if (decryptedMasterKey.isNullOrBlank()) return null
        val ctLine = meta.firstOrNull { it.startsWith("encryption_cipher_text:") } ?: return null
        val ct = ctLine.substringAfter("encryption_cipher_text:").trim()
        if (ct.isBlank()) return null
        return runCatching { JoplinE2ee.decryptString(ct, decryptedMasterKey) }.getOrNull()
    }

    internal fun buildEncryptedJoplinNoteEnvelope(
        id: String,
        parentId: String,
        nowIso: String,
        cipherText: String,
    ): String {
        // Same field set and ordering Joplin itself writes for an encrypted note: the body is
        // empty and the real content lives in encryption_cipher_text. created_time matters
        // because the server validates every metadata property it receives.
        val props = listOf(
            "id: $id",
            "parent_id: $parentId",
            "created_time: $nowIso",
            "updated_time: $nowIso",
            "is_conflict: 0",
            "latitude: 0.00000000",
            "longitude: 0.00000000",
            "altitude: 0.0000",
            "author: ",
            "source_url: ",
            "is_todo: 0",
            "todo_due: 0",
            "todo_completed: 0",
            "source: sovervox",
            "source_application: app.sovervox.assistant",
            "application_data: ",
            "order: 0",
            "user_created_time: $nowIso",
            "user_updated_time: $nowIso",
            "encryption_cipher_text: $cipherText",
            "encryption_applied: 1",
            "markup_language: 1",
            "is_shared: 0",
            "share_id: ",
            "conflict_original_id: ",
            "master_key_id: ",
            "user_data: ",
            "type_: 1",
        )
        // No trailing newline: see buildJoplinNotePayload.
        return "\n\n${props.joinToString("\n")}"
    }

    internal fun buildJoplinNotePayload(
        id: String,
        title: String,
        body: String,
        parentId: String,
        nowIso: String,
    ): String {
        val props = listOf(
            "id: $id",
            "parent_id: $parentId",
            "created_time: $nowIso",
            "updated_time: $nowIso",
            "is_conflict: 0",
            "latitude: 0.00000000",
            "longitude: 0.00000000",
            "altitude: 0.0000",
            "author: ",
            "source_url: ",
            "is_todo: 0",
            "todo_due: 0",
            "todo_completed: 0",
            "source: sovervox",
            "source_application: app.sovervox.assistant",
            "application_data: ",
            "order: 0",
            "user_created_time: $nowIso",
            "user_updated_time: $nowIso",
            "encryption_cipher_text: ",
            "encryption_applied: 0",
            "markup_language: 1",
            "is_shared: 0",
            "share_id: ",
            "conflict_original_id: ",
            "master_key_id: ",
            "user_data: ",
            "type_: 1",
        )
        // Joplin's serializer joins the metadata lines without a trailing newline, and its
        // unserialize() walks backwards from the last line and stops at the first blank one.
        // A trailing "\n" would make that first line blank, so no property would be read at all
        // and Joplin Server would reject the item with "Missing required property: type_".
        return "${title.ifBlank { "Quick Note" }}\n\n${body}\n\n${props.joinToString("\n")}"
    }

    internal fun parseJoplinNote(raw: String, decryptedMasterKey: String? = null): Pair<String, String>? {
        val normalized = raw.replace("\r\n", "\n")
        val lines = normalized.lines()
        if (lines.isEmpty()) return null
        val metaStart = lines.indexOfLast { it.startsWith("id: ") }
        if (metaStart < 0) return null
        val metaLines = lines.subList(metaStart, lines.size)
        val isNote = metaLines.any { it.trim() == "type_: 1" }
        if (!isNote) return null
        if (metaLines.any { it.trim() == "encryption_applied: 1" }) {
            val decrypted = decryptIfNeeded(normalized, decryptedMasterKey)
            return if (decrypted != null) {
                parseJoplinNote(decrypted, null)
            } else {
                lines.first().trim() to "encryption_applied"
            }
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

    // ---- Local On-Device Private Notes (Android Keystore AES-256-GCM encrypted) ----

    private fun legacyLocalFile(ctx: Context): File = File(ctx.filesDir, "voxa_local_notes.json")

    private fun loadLocalNotesJson(ctx: Context): JSONArray {
        val encrypted = SecretStore.read(ctx, ConfigStore.SECRET_LOCAL_NOTES)
        if (!encrypted.isNullOrBlank()) {
            return runCatching { JSONArray(encrypted) }.getOrDefault(JSONArray())
        }
        // Seamless one-time migration from legacy plaintext file -> Android Keystore AES-256-GCM
        val legacy = legacyLocalFile(ctx)
        if (legacy.isFile) {
            val raw = runCatching { legacy.readText() }.getOrNull()
            if (!raw.isNullOrBlank()) {
                val parsed = runCatching { JSONArray(raw) }.getOrNull()
                if (parsed != null) {
                    SecretStore.save(ctx, ConfigStore.SECRET_LOCAL_NOTES, parsed.toString())
                    runCatching { legacy.delete() }
                    return parsed
                }
            }
            runCatching { legacy.delete() }
        }
        return JSONArray()
    }

    fun addLocalNote(ctx: Context, title: String, body: String): Result<String> = runCatching {
        val arr = loadLocalNotesJson(ctx)
        arr.put(
            JSONObject()
                .put("id", UUID.randomUUID().toString().take(8))
                .put("title", title.trim())
                .put("body", body.trim())
                .put("updated_at", System.currentTimeMillis()),
        )
        SecretStore.save(ctx, ConfigStore.SECRET_LOCAL_NOTES, arr.toString())
        runCatching { legacyLocalFile(ctx).delete() }
        "Saved local note '${title.trim()}'."
    }

    fun searchLocalNotes(ctx: Context, query: String?, limit: Int = 10): List<NoteItem> {
        val arr = loadLocalNotesJson(ctx)
        if (arr.length() == 0) return emptyList()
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
