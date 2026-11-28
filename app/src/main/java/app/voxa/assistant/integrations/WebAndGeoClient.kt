package app.voxa.assistant.integrations

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class GeoPlace(
    val displayName: String,
    val lat: Double,
    val lon: Double,
)

data class WebSearchHit(
    val title: String,
    val url: String,
    val snippet: String,
)

/**
 * Privacy-respecting OpenStreetMap Nominatim geocoder + private SearXNG search client.
 */
class WebAndGeoClient(
    private val http: OkHttpClient,
) {
    fun geocode(
        nominatimBaseUrl: String,
        query: String,
        nearLat: Double? = null,
        nearLon: Double? = null,
    ): Result<GeoPlace> = runCatching {
        val base = nominatimBaseUrl.trim().trimEnd('/')
        val encoded = Uri.encode(query.trim())
        val viewbox = if (nearLat != null && nearLon != null) {
            // ~50km soft bias box around coarse position
            val d = 0.45
            "&viewbox=${nearLon - d},${nearLat + d},${nearLon + d},${nearLat - d}"
        } else {
            ""
        }
        val url = "$base/search?q=$encoded&format=jsonv2&limit=1$viewbox"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "VoxaAssistant/0.1 (GrapheneOS; private personal assistant)")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Geocoder HTTP ${resp.code}")
            val arr = JSONArray(body)
            if (arr.length() == 0) error("No location found for '$query'")
            val first = arr.getJSONObject(0)
            GeoPlace(
                displayName = first.optString("display_name", query),
                lat = first.getString("lat").toDouble(),
                lon = first.getString("lon").toDouble(),
            )
        }
    }

    fun searchSearxng(searxngBaseUrl: String, query: String, limit: Int = 5): Result<List<WebSearchHit>> = runCatching {
        val base = searxngBaseUrl.trim().trimEnd('/')
        val url = "$base/search?format=json&q=${Uri.encode(query.trim())}"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("SearXNG HTTP ${resp.code}: ${body.take(150)}")
            val arr = JSONObject(body).optJSONArray("results") ?: JSONArray()
            buildList {
                for (i in 0 until minOf(limit, arr.length())) {
                    val o = arr.getJSONObject(i)
                    add(
                        WebSearchHit(
                            title = o.optString("title"),
                            url = o.optString("url"),
                            snippet = o.optString("content").take(350),
                        ),
                    )
                }
            }
        }
    }
}
