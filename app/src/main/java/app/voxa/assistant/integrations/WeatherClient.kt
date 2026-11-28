package app.voxa.assistant.integrations

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale

/**
 * Privacy-respecting weather client powered by Open-Meteo (no API key, no Google, no tracking).
 */
class WeatherClient(private val http: OkHttpClient) {
    fun getForecast(lat: Double, lon: Double, locationLabel: String, fahrenheit: Boolean = true): Result<String> = runCatching {
        val unitParam = if (fahrenheit) "&temperature_unit=fahrenheit&wind_speed_unit=mph" else "&temperature_unit=celsius&wind_speed_unit=kmh"
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=3&timezone=auto%s",
            lat,
            lon,
            unitParam,
        )
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", "VoxaAssistant/0.5 (GrapheneOS)")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Open-Meteo HTTP ${resp.code}")
            formatForecastJson(body, locationLabel, fahrenheit)
        }
    }

    internal fun formatForecastJson(raw: String, label: String, fahrenheit: Boolean): String {
        val root = JSONObject(raw)
        val deg = if (fahrenheit) "°F" else "°C"
        val spd = if (fahrenheit) "mph" else "km/h"
        val cur = root.optJSONObject("current")
        val sb = StringBuilder()
        sb.append("Weather for $label:\n")
        if (cur != null) {
            val temp = cur.optDouble("temperature_2m")
            val feels = cur.optDouble("apparent_temperature")
            val hum = cur.optInt("relative_humidity_2m")
            val wind = cur.optDouble("wind_speed_10m")
            val cond = wmoDescription(cur.optInt("weather_code", -1))
            sb.append(
                String.format(
                    Locale.US,
                    "Now: %.0f%s (feels like %.0f%s), %s, humidity %d%%, wind %.0f %s.\n",
                    temp, deg, feels, deg, cond, hum, wind, spd,
                ),
            )
        }
        val daily = root.optJSONObject("daily")
        if (daily != null) {
            val times = daily.optJSONArray("time")
            val maxs = daily.optJSONArray("temperature_2m_max")
            val mins = daily.optJSONArray("temperature_2m_min")
            val codes = daily.optJSONArray("weather_code")
            val rain = daily.optJSONArray("precipitation_probability_max")
            if (times != null && maxs != null && mins != null) {
                for (i in 0 until minOf(3, times.length())) {
                    val day = times.optString(i)
                    val hi = maxs.optDouble(i)
                    val lo = mins.optDouble(i)
                    val cond = wmoDescription(codes?.optInt(i, -1) ?: -1)
                    val r = rain?.optInt(i, 0) ?: 0
                    sb.append(String.format(Locale.US, "- %s: %s, high %.0f%s / low %.0f%s, rain chance %d%%\n", day, cond, hi, deg, lo, deg, r))
                }
            }
        }
        return sb.toString().trim()
    }

    private fun wmoDescription(code: Int): String = when (code) {
        0 -> "Clear sky"
        1, 2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Fog"
        51, 53, 55 -> "Drizzle"
        61, 63, 65 -> "Rain"
        66, 67 -> "Freezing rain"
        71, 73, 75, 77 -> "Snow"
        80, 81, 82 -> "Rain showers"
        85, 86 -> "Snow showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Mixed conditions"
    }
}
