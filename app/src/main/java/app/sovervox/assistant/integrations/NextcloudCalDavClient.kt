package app.sovervox.assistant.integrations

import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

data class NextcloudTaskList(
    val name: String,
    val href: String,
)

data class NextcloudTask(
    val uid: String,
    val summary: String,
    val status: String,
    val due: String?,
    val description: String?,
    val href: String,
    val rawIcs: String,
)

/**
 * Lightweight Nextcloud CalDAV VTODO client.
 * Reads, creates, and completes tasks directly on Nextcloud so they sync seamlessly to Tasks.org via DAVx5.
 */
class NextcloudCalDavClient(
    private val http: OkHttpClient,
) {
    companion object {
        private val XML_MEDIA = "application/xml; charset=utf-8".toMediaType()
        private val ICS_MEDIA = "text/calendar; charset=utf-8".toMediaType()
        private val UTC_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")

        internal fun buildVtodoIcs(
            uid: String,
            summary: String,
            dueIso: String?,
            notes: String?,
            nowUtc: ZonedDateTime = ZonedDateTime.now(ZoneOffset.UTC),
        ): String {
            val stamp = nowUtc.format(UTC_FORMAT)
            val lines = mutableListOf(
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//Sovervox//CalDAV VTODO//EN",
                "BEGIN:VTODO",
                "UID:$uid",
                "DTSTAMP:$stamp",
                "CREATED:$stamp",
                "LAST-MODIFIED:$stamp",
                "SUMMARY:${escapeIcsText(summary)}",
                "STATUS:NEEDS-ACTION",
            )
            dueIso?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                parseIsoToUtc(raw)?.let { dueUtc ->
                    lines += "DUE:${dueUtc.format(UTC_FORMAT)}"
                }
            }
            notes?.trim()?.takeIf { it.isNotEmpty() }?.let {
                lines += "DESCRIPTION:${escapeIcsText(it)}"
            }
            lines += "END:VTODO"
            lines += "END:VCALENDAR"
            return lines.joinToString("\r\n") + "\r\n"
        }

        internal fun markVtodoCompleted(rawIcs: String, nowUtc: ZonedDateTime = ZonedDateTime.now(ZoneOffset.UTC)): String {
            val stamp = nowUtc.format(UTC_FORMAT)
            val unfolded = unfoldIcs(rawIcs)
            val lines = unfolded.split(Regex("\r?\n")).filter { it.isNotBlank() }.toMutableList()
            lines.removeAll { it.startsWith("STATUS:") || it.startsWith("COMPLETED:") || it.startsWith("PERCENT-COMPLETE:") || it.startsWith("LAST-MODIFIED:") }
            val endIdx = lines.indexOfLast { it.equals("END:VTODO", ignoreCase = true) }
            val insertAt = if (endIdx >= 0) endIdx else lines.size
            lines.add(insertAt, "STATUS:COMPLETED")
            lines.add(insertAt + 1, "PERCENT-COMPLETE:100")
            lines.add(insertAt + 2, "COMPLETED:$stamp")
            lines.add(insertAt + 3, "LAST-MODIFIED:$stamp")
            return lines.joinToString("\r\n") + "\r\n"
        }

        internal fun parseTaskListsFromPropfind(xml: String): List<NextcloudTaskList> {
            val responses = Regex("<[^:>]*:?response\\b[^>]*>([\\s\\S]*?)</[^:>]*:?response>", RegexOption.IGNORE_CASE)
                .findAll(xml)
            val result = mutableListOf<NextcloudTaskList>()
            for (m in responses) {
                val block = m.groupValues[1]
                if (!block.contains("VTODO", ignoreCase = true)) continue
                val href = extractXmlTag(block, "href") ?: continue
                val displayName = extractXmlTag(block, "displayname")?.takeIf { it.isNotBlank() }
                    ?: href.trimEnd('/').substringAfterLast('/')
                result += NextcloudTaskList(name = unescapeXml(displayName), href = href.trim())
            }
            return result
        }

        internal fun parseTasksFromReport(xml: String): List<NextcloudTask> {
            val responses = Regex("<[^:>]*:?response\\b[^>]*>([\\s\\S]*?)</[^:>]*:?response>", RegexOption.IGNORE_CASE)
                .findAll(xml)
            val tasks = mutableListOf<NextcloudTask>()
            for (m in responses) {
                val block = m.groupValues[1]
                val href = extractXmlTag(block, "href") ?: continue
                val rawIcs = extractXmlTag(block, "calendar-data")?.let(::unescapeXml) ?: continue
                if (!rawIcs.contains("BEGIN:VTODO", ignoreCase = true)) continue
                val unfolded = unfoldIcs(rawIcs)
                val fields = HashMap<String, String>()
                var inTodo = false
                for (line in unfolded.split(Regex("\r?\n"))) {
                    if (line.equals("BEGIN:VTODO", ignoreCase = true)) {
                        inTodo = true
                        continue
                    }
                    if (line.equals("END:VTODO", ignoreCase = true)) {
                        inTodo = false
                        continue
                    }
                    if (!inTodo) continue
                    val colon = line.indexOf(':')
                    if (colon <= 0) continue
                    val key = line.substring(0, colon).substringBefore(';').uppercase()
                    val value = line.substring(colon + 1)
                    fields.putIfAbsent(key, value)
                }
                val uid = fields["UID"]?.takeIf { it.isNotBlank() } ?: continue
                val summary = unescapeIcsText(fields["SUMMARY"].orEmpty())
                val status = fields["STATUS"]?.uppercase() ?: "NEEDS-ACTION"
                val due = fields["DUE"]
                val desc = fields["DESCRIPTION"]?.let(::unescapeIcsText)
                tasks += NextcloudTask(
                    uid = uid,
                    summary = summary,
                    status = status,
                    due = due,
                    description = desc,
                    href = href.trim(),
                    rawIcs = rawIcs,
                )
            }
            return tasks
        }

        private fun extractXmlTag(xml: String, localName: String): String? {
            val rx = Regex("<(?:[a-zA-Z0-9_-]+:)?$localName\\b[^>]*>([\\s\\S]*?)</(?:[a-zA-Z0-9_-]+:)?$localName>", RegexOption.IGNORE_CASE)
            return rx.find(xml)?.groupValues?.get(1)?.trim()
        }

        private fun unescapeXml(s: String): String = s
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")

        private fun unfoldIcs(s: String): String = s.replace(Regex("\r?\n[ \t]"), "")

        private fun escapeIcsText(s: String): String = s
            .replace("\\", "\\\\")
            .replace("\r\n", "\\n")
            .replace("\n", "\\n")
            .replace(",", "\\,")
            .replace(";", "\\;")

        private fun unescapeIcsText(s: String): String = s
            .replace("\\n", "\n")
            .replace("\\N", "\n")
            .replace("\\,", ",")
            .replace("\\;", ";")
            .replace("\\\\", "\\")

        private fun parseIsoToUtc(raw: String): ZonedDateTime? {
            runCatching { return ZonedDateTime.parse(raw).withZoneSameInstant(ZoneOffset.UTC) }
            runCatching {
                val ldt = LocalDateTime.parse(raw)
                return ldt.atZone(ZonedDateTime.now().zone).withZoneSameInstant(ZoneOffset.UTC)
            }
            runCatching {
                val ld = java.time.LocalDate.parse(raw)
                return ld.atTime(9, 0).atZone(ZonedDateTime.now().zone).withZoneSameInstant(ZoneOffset.UTC)
            }
            return null
        }

        internal fun resolveSameOriginHref(baseUrl: String, href: String): String {
            val base = URI(baseUrl.trim().trimEnd('/') + "/")
            val resolved = base.resolve(href.trim())
            val sameOrigin = resolved.scheme.equals(base.scheme, ignoreCase = true) &&
                resolved.host != null &&
                resolved.host.equals(base.host, ignoreCase = true) &&
                effectivePort(resolved) == effectivePort(base)
            require(sameOrigin) { "Refusing cross-origin CalDAV href '${href.take(80)}' (does not match ${base.host})" }
            return resolved.toString()
        }

        private fun effectivePort(uri: URI): Int =
            if (uri.port != -1) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
    }

    private fun resolveHref(baseUrl: String, href: String): String = resolveSameOriginHref(baseUrl, href)

    fun listTaskLists(baseUrl: String, username: String, password: String): Result<List<NextcloudTaskList>> = runCatching {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val homeUrl = "$cleanBase/remote.php/dav/calendars/${username.trim()}/"
        val body = """
            <?xml version="1.0" encoding="utf-8" ?>
            <d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
              <d:prop>
                <d:displayname />
                <c:supported-calendar-component-set />
              </d:prop>
            </d:propfind>
        """.trimIndent()
        val req = Request.Builder()
            .url(homeUrl)
            .method("PROPFIND", body.toRequestBody(XML_MEDIA))
            .header("Authorization", Credentials.basic(username.trim(), password))
            .header("Depth", "1")
            .build()
        http.newCall(req).execute().use { resp ->
            val xml = resp.body?.string().orEmpty()
            if (resp.code !in 200..299) error("Nextcloud PROPFIND HTTP ${resp.code}: ${xml.take(180)}")
            parseTaskListsFromPropfind(xml)
        }
    }

    private fun pickList(lists: List<NextcloudTaskList>, requested: String?, defaultName: String): NextcloudTaskList {
        if (lists.isEmpty()) error("No Nextcloud VTODO task lists found. Create a task list in Nextcloud Tasks first.")
        val wanted = requested?.trim()?.takeIf { it.isNotEmpty() } ?: defaultName.trim().takeIf { it.isNotEmpty() }
        if (wanted != null) {
            lists.firstOrNull { it.name.equals(wanted, ignoreCase = true) }?.let { return it }
            lists.firstOrNull { it.name.contains(wanted, ignoreCase = true) }?.let { return it }
        }
        return lists.first()
    }

    fun listOpenTasks(
        baseUrl: String,
        username: String,
        password: String,
        listName: String?,
        defaultListName: String,
    ): Result<Pair<NextcloudTaskList, List<NextcloudTask>>> = runCatching {
        val lists = listTaskLists(baseUrl, username, password).getOrThrow()
        val list = pickList(lists, listName, defaultListName)
        val reportUrl = resolveHref(baseUrl, list.href)
        val body = """
            <?xml version="1.0" encoding="utf-8" ?>
            <c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
              <d:prop>
                <d:getetag />
                <c:calendar-data />
              </d:prop>
              <c:filter>
                <c:comp-filter name="VCALENDAR">
                  <c:comp-filter name="VTODO" />
                </c:comp-filter>
              </c:filter>
            </c:calendar-query>
        """.trimIndent()
        val req = Request.Builder()
            .url(reportUrl)
            .method("REPORT", body.toRequestBody(XML_MEDIA))
            .header("Authorization", Credentials.basic(username.trim(), password))
            .header("Depth", "1")
            .build()
        http.newCall(req).execute().use { resp ->
            val xml = resp.body?.string().orEmpty()
            if (resp.code !in 200..299) error("Nextcloud REPORT HTTP ${resp.code}: ${xml.take(180)}")
            val open = parseTasksFromReport(xml).filter { it.status != "COMPLETED" && it.status != "CANCELLED" }
            list to open
        }
    }

    fun addTask(
        baseUrl: String,
        username: String,
        password: String,
        title: String,
        dueIso: String?,
        notes: String?,
        listName: String?,
        defaultListName: String,
    ): Result<String> = runCatching {
        val lists = listTaskLists(baseUrl, username, password).getOrThrow()
        val list = pickList(lists, listName, defaultListName)
        val uid = "sovervox-${UUID.randomUUID()}"
        val ics = buildVtodoIcs(uid, title.trim(), dueIso, notes)
        val putUrl = resolveHref(baseUrl, list.href).trimEnd('/') + "/$uid.ics"
        val req = Request.Builder()
            .url(putUrl)
            .put(ics.toRequestBody(ICS_MEDIA))
            .header("Authorization", Credentials.basic(username.trim(), password))
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code !in 200..299) {
                val body = resp.body?.string().orEmpty()
                error("Nextcloud PUT HTTP ${resp.code}: ${body.take(180)}")
            }
            "Added reminder '${title.trim()}' to Nextcloud list '${list.name}'."
        }
    }

    fun completeTask(
        baseUrl: String,
        username: String,
        password: String,
        query: String,
        listName: String?,
        defaultListName: String,
    ): Result<String> = runCatching {
        val (list, open) = listOpenTasks(baseUrl, username, password, listName, defaultListName).getOrThrow()
        val q = query.trim().lowercase()
        val target = open.firstOrNull { it.uid.equals(query.trim(), ignoreCase = true) }
            ?: open.firstOrNull { it.summary.equals(q, ignoreCase = true) }
            ?: open.firstOrNull { it.summary.lowercase().contains(q) }
            ?: error("No open reminder matching '$query' in '${list.name}'.")
        val updatedIcs = markVtodoCompleted(target.rawIcs)
        val putUrl = resolveHref(baseUrl, target.href)
        val req = Request.Builder()
            .url(putUrl)
            .put(updatedIcs.toRequestBody(ICS_MEDIA))
            .header("Authorization", Credentials.basic(username.trim(), password))
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code !in 200..299) {
                val body = resp.body?.string().orEmpty()
                error("Nextcloud PUT HTTP ${resp.code}: ${body.take(180)}")
            }
            "Completed reminder '${target.summary}' in '${list.name}'."
        }
    }
}
