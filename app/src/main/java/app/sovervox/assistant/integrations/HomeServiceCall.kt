package app.sovervox.assistant.integrations

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Immutable: the endpoint and body inspected by the lock gate are the ones sent to HA. */
internal class HomeServiceCall private constructor(
    val domain: String,
    val service: String,
    val payload: String,
    val targetLabel: String,
    val routine: Boolean,
    /** False when the request carries no target at all, so HA would broadcast to every entity of the domain. */
    val targeted: Boolean,
) {
    companion object {
        private val slug = Regex("[a-z0-9_]+")
        private val entity = Regex("[a-z0-9_]+\\.[a-z0-9_]+")
        private val power = setOf("turn_on", "turn_off", "toggle")
        private val services = mapOf(
            "light" to power, "switch" to power,
            "climate" to setOf("turn_on", "turn_off", "set_temperature", "set_hvac_mode", "set_fan_mode", "set_preset_mode", "set_humidity", "set_swing_mode"),
            "fan" to power + setOf("set_percentage", "increase_speed", "decrease_speed", "set_preset_mode", "oscillate", "set_direction"),
            "humidifier" to power + setOf("set_humidity", "set_mode"),
        )
        // The whole body must be understood: no room/device selectors, opaque commands, scenes or helpers.
        private val fields = mapOf(
            "light" to setOf("brightness", "brightness_pct", "brightness_step", "brightness_step_pct", "transition", "color_temp_kelvin", "color_temp", "rgb_color", "rgbw_color", "rgbww_color", "hs_color", "xy_color", "color_name", "white", "effect", "flash"),
            "climate" to setOf("temperature", "target_temp_low", "target_temp_high", "hvac_mode", "fan_mode", "preset_mode", "humidity", "swing_mode"),
            "fan" to setOf("percentage", "percentage_step", "preset_mode", "oscillating", "direction"),
            "humidifier" to setOf("humidity", "mode"),
        )
        // Concatenated names ("frontdoor", "garagedoor") carry no underscore before the keyword,
        // so the suffix alternative catches them; an over-match only ever costs an unlock prompt.
        private val securityRelay = Regex("(?:^|_)(?:lock|unlock|deadbolt|bolt|alarm|siren|security|arm|armed|disarm|camera|keypad|opener|latch|strike|release|barrier|doorbell)(?:[0-9]+)?(?:_|$)|(?:lock|unlock|deadbolt|alarm|siren|doorbell)[0-9]*$")
        private val entryRelay = Regex("(?:^|_)(?:door|garage|gate)(?:[0-9]+)?(?:_|$)|(?:door|garage|gate)[0-9]*$")
        private val lamp = Regex("(?:^|_)(?:lights?|lamps?|bulbs?|lighting)$")

        private fun protectedRelay(id: String): Boolean {
            val name = id.substringAfter('.')
            return id.startsWith("switch.") && (securityRelay.containsMatchIn(name) ||
                (entryRelay.containsMatchIn(name) && !lamp.containsMatchIn(name)))
        }

        private fun targets(value: Any?): List<String>? = when (value) {
            null -> emptyList()
            is String -> value.split(',').map { it.trim() }
            is JSONArray -> (0 until value.length()).map { (value.opt(it) as? String)?.trim() ?: return null }
            else -> null
        }

        fun parse(domain: String, service: String, entityId: Any?, extraDataJson: String?): HomeServiceCall {
            val d = domain.trim().lowercase()
            val s = service.trim().lowercase()
            require(slug.matches(d) && slug.matches(s)) { "Invalid Home Assistant domain or service." }
            val data = if (extraDataJson.isNullOrBlank()) JSONObject() else {
                val json = JSONTokener(extraDataJson)
                (json.nextValue() as? JSONObject)?.takeIf { json.nextClean() == '\u0000' }
                    ?: throw IllegalArgumentException("Service data must be one JSON object.")
            }
            val outer = requireNotNull(targets(entityId)) { "Invalid entity_id." }
            val inner = requireNotNull(targets(data.opt("entity_id"))) { "Invalid service data entity_id." }
            require(entityId == null || !data.has("entity_id") || outer == inner) { "Conflicting entity_id targets." }
            val sourcePresent = entityId != null || data.has("entity_id")
            val ids = if (entityId != null) outer else inner
            if (sourcePresent) {
                // A target that parsed to nothing would otherwise be offered for unlock and then sent as a no-op.
                require(ids.isNotEmpty()) { "Empty entity_id target." }
                require(ids.none { it.isEmpty() }) { "Blank entity_id in target list." }
                if (ids.singleOrNull() != "all") {
                    require(ids.all { entity.matches(it) }) { "Malformed entity_id target." }
                    val domains = ids.map { it.substringBefore('.') }.toSet()
                    require(domains.size == 1) { "Mixed entity_id domains." }
                    require(d == "homeassistant" || domains.single() == d) { "entity_id does not match the service domain." }
                }
            }
            // Preserve an explicit target list verbatim; an absent one stays absent and needs unlock + confirmation.
            if (ids.isNotEmpty()) data.put("entity_id", if (ids.size == 1) ids.first() else JSONArray(ids))

            val targetDomain = ids.firstOrNull()?.substringBefore('.')
            val exactTargets = sourcePresent && targetDomain != null && ids.all {
                entity.matches(it) && it.substringBefore('.') == targetDomain && !protectedRelay(it)
            }
            val routine = exactTargets && (d == targetDomain || (d == "homeassistant" && s in power)) &&
                s in services[targetDomain].orEmpty() && data.keys().asSequence().all { it == "entity_id" || it in fields[targetDomain].orEmpty() }
            // Never dispatch the generic service on the lock screen. The narrow service also limits HA's scope.
            return HomeServiceCall(if (routine) targetDomain else d, s, data.toString(), ids.joinToString(", "), routine, sourcePresent)
        }
    }
}
