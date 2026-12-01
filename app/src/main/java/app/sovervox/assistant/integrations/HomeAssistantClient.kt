package app.sovervox.assistant.integrations

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class HaEntityState(
    val entityId: String,
    val state: String,
    val friendlyName: String,
    val domain: String,
    val attributesSummary: String,
)

/**
 * Direct Home Assistant REST API client.
 * Connects over Tailscale HTTPS (including through exit nodes — no artificial /10 restriction).
 */
class HomeAssistantClient(
    private val http: OkHttpClient,
) {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private val CONTROLLABLE_DOMAINS = setOf(
            "light", "switch", "climate", "cover", "lock", "fan", "media_player",
            "scene", "script", "input_boolean", "vacuum", "humidifier", "sensor", "binary_sensor", "alarm_control_panel",
        )
    }

    fun testConnection(baseUrl: String, token: String): Result<String> = runCatching {
        val url = "${baseUrl.trim().trimEnd('/')}/api/"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(160)}")
            JSONObject(body).optString("message", "Connected to Home Assistant")
        }
    }

    fun listEntities(
        baseUrl: String,
        token: String,
        query: String? = null,
        domain: String? = null,
        limit: Int = 40,
    ): Result<List<HaEntityState>> = runCatching {
        val url = "${baseUrl.trim().trimEnd('/')}/api/states"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(180)}")
            parseEntities(body, query, domain, limit)
        }
    }

    internal fun callService(
        baseUrl: String,
        token: String,
        call: HomeServiceCall,
    ): Result<String> = runCatching {
        val url = "${baseUrl.trim().trimEnd('/')}/api/services/${call.domain}/${call.service}"
        val req = Request.Builder()
            .url(url)
            .post(call.payload.toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(180)}")
            val changedCount = runCatching { JSONArray(body).length() }.getOrDefault(0)
            "Called ${call.domain}.${call.service}" +
                (if (call.targetLabel.isEmpty()) "" else " on ${call.targetLabel}") +
                if (changedCount > 0) " ($changedCount state update(s))." else "."
        }
    }

    internal fun parseEntities(
        rawJson: String,
        query: String?,
        domain: String?,
        limit: Int,
    ): List<HaEntityState> {
        val arr = JSONArray(rawJson)
        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val dom = domain?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val matches = mutableListOf<HaEntityState>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val entityId = o.optString("entity_id")
            val entityDomain = entityId.substringBefore('.', "")
            if (dom != null && entityDomain != dom) continue
            if (dom == null && q == null && entityDomain !in CONTROLLABLE_DOMAINS) continue

            val state = o.optString("state")
            val attrs = o.optJSONObject("attributes")
            val friendly = attrs?.optString("friendly_name").orEmpty().ifBlank { entityId }

            if (q != null) {
                val hay = "$entityId $friendly".lowercase()
                val terms = q.split(Regex("\\s+")).filter { it.isNotBlank() }
                if (!terms.all { it in hay }) continue
            }

            val summaryParts = buildList {
                attrs?.optString("unit_of_measurement")?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (attrs != null && attrs.has("temperature")) add("target=${attrs.opt("temperature")}")
                if (attrs != null && attrs.has("current_temperature")) add("current=${attrs.opt("current_temperature")}")
                if (attrs != null && attrs.has("brightness")) {
                    val pct = (attrs.optInt("brightness") * 100) / 255
                    add("brightness=${pct}%")
                }
            }

            matches += HaEntityState(
                entityId = entityId,
                state = state,
                friendlyName = friendly,
                domain = entityDomain,
                attributesSummary = summaryParts.joinToString(", "),
            )
            if (matches.size >= limit) break
        }
        return matches
    }
}
