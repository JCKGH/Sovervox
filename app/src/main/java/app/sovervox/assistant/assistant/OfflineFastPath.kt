package app.sovervox.assistant.assistant

/**
 * High-precision offline fast-path for unambiguous, zero-ambiguity local commands.
 * Runs only when the utterance cleanly matches a strict pattern so it never mis-fires on complex prompts;
 * anything even slightly ambiguous returns null and goes straight to the configured AI API.
 */
sealed class OfflineAction {
    data class Flashlight(val on: Boolean) : OfflineAction()
    data class SetTimer(val seconds: Int, val label: String?) : OfflineAction()
    data class SetAlarm(val hour: Int, val minute: Int) : OfflineAction()
    data class Media(val command: String) : OfflineAction()
}

object OfflineFastPath {
    private val FLASHLIGHT_ON = Regex("^(please\\s+)?(turn|switch)\\s+(on\\s+the\\s+|the\\s+)?flashlight(\\s+on)?$|^flashlight\\s+on$", RegexOption.IGNORE_CASE)
    private val FLASHLIGHT_OFF = Regex("^(please\\s+)?(turn|switch)\\s+(off\\s+the\\s+|the\\s+)?flashlight(\\s+off)?$|^flashlight\\s+off$", RegexOption.IGNORE_CASE)

    private val TIMER_RX = Regex(
        "^(?:please\\s+)?(?:set|start)\\s+(?:a\\s+)?(?:(\\w+)\\s+)?timer\\s+(?:for\\s+)?(\\d+)\\s*(second|seconds|sec|secs|minute|minutes|min|mins|hour|hours|hr|hrs)(?:\\s+(?:and\\s+)?(\\d+)\\s*(second|seconds|sec|secs|minute|minutes|min|mins))?$",
        RegexOption.IGNORE_CASE,
    )

    private val ALARM_RX = Regex(
        "^(?:please\\s+)?set\\s+(?:an?\\s+)?alarm\\s+(?:for\\s+)?(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)?$",
        RegexOption.IGNORE_CASE,
    )

    private val MEDIA_MAP = mapOf(
        "pause" to "pause",
        "pause music" to "pause",
        "pause media" to "pause",
        "resume" to "play",
        "resume music" to "play",
        "play music" to "play",
        "next track" to "next",
        "next song" to "next",
        "skip song" to "next",
        "skip track" to "next",
        "previous track" to "previous",
        "previous song" to "previous",
        "stop music" to "stop",
    )

    fun match(raw: String): OfflineAction? {
        val text = raw.trim().trimEnd('.', '!', '?').replace(Regex("\\s+"), " ")
        if (text.isEmpty() || text.length > 80) return null

        if (FLASHLIGHT_ON.matches(text)) return OfflineAction.Flashlight(true)
        if (FLASHLIGHT_OFF.matches(text)) return OfflineAction.Flashlight(false)

        MEDIA_MAP[text.lowercase()]?.let { return OfflineAction.Media(it) }

        TIMER_RX.matchEntire(text)?.let { m ->
            val label = m.groupValues[1].takeIf { it.isNotBlank() && !it.equals("countdown", true) }
            val v1 = m.groupValues[2].toIntOrNull() ?: return null
            val u1 = unitSeconds(m.groupValues[3]) ?: return null
            var total = v1 * u1
            if (m.groupValues[4].isNotBlank()) {
                val v2 = m.groupValues[4].toIntOrNull() ?: return null
                val u2 = unitSeconds(m.groupValues[5]) ?: return null
                total += v2 * u2
            }
            if (total in 1..86_400) return OfflineAction.SetTimer(total, label)
        }

        ALARM_RX.matchEntire(text)?.let { m ->
            var hour = m.groupValues[1].toIntOrNull() ?: return null
            val min = if (m.groupValues[2].isNotBlank()) m.groupValues[2].toIntOrNull() ?: return null else 0
            val ampm = m.groupValues[3].lowercase().replace(".", "")
            if (min !in 0..59) return null
            when (ampm) {
                "am" -> {
                    if (hour !in 1..12) return null
                    if (hour == 12) hour = 0
                }
                "pm" -> {
                    if (hour !in 1..12) return null
                    if (hour < 12) hour += 12
                }
                "" -> {
                    if (hour !in 0..23) return null
                }
                else -> return null
            }
            return OfflineAction.SetAlarm(hour, min)
        }

        return null
    }

    private fun unitSeconds(unit: String): Int? = when (unit.lowercase()) {
        "second", "seconds", "sec", "secs" -> 1
        "minute", "minutes", "min", "mins" -> 60
        "hour", "hours", "hr", "hrs" -> 3600
        else -> null
    }
}
