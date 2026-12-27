package app.sovervox.assistant.llm

import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI tool schemas offered to the LLM.
 * High-risk tools (make_call, send_sms, reply_to_message) ALWAYS pass through the on-device confirmation gate.
 */
object ToolDefinitions {
    private fun prop(type: String, description: String, enumValues: List<String>? = null): JSONObject =
        JSONObject().apply {
            put("type", type)
            put("description", description)
            if (enumValues != null) put("enum", JSONArray(enumValues))
        }

    private fun fn(
        name: String,
        description: String,
        properties: Map<String, JSONObject>,
        required: List<String> = emptyList(),
    ): JSONObject = JSONObject().apply {
        put("type", "function")
        put(
            "function",
            JSONObject().apply {
                put("name", name)
                put("description", description)
                put(
                    "parameters",
                    JSONObject().apply {
                        put("type", "object")
                        put("properties", JSONObject().apply { properties.forEach { (k, v) -> put(k, v) } })
                        if (required.isNotEmpty()) put("required", JSONArray(required))
                    },
                )
            },
        )
    }

    fun all(
        includeHomeAssistant: Boolean,
        includeNextcloud: Boolean,
        includeSearxng: Boolean,
        includeNotifications: Boolean,
        chatApps: List<Pair<String, String>> = emptyList(),
    ): JSONArray = JSONArray().apply {
        val appIds = chatApps.map { it.first }
        val appHelp = if (chatApps.isEmpty()) {
            "Omit `app` to use the system dialer / default SMS app."
        } else {
            "Optional `app`: omit for the system dialer or default SMS app. Pass one of " +
                chatApps.joinToString(", ") { "${it.first}=${it.second}" } +
                " only when the user names that app, or when replying to a message that arrived there."
        }
        // Contacts, calls, SMS
        put(
            fn(
                "lookup_contact",
                "Find a person's phone number, email, or postal address from the phone's contacts (including DAVx5 Nextcloud contacts). Always call this before making a call, sending an SMS, or navigating to a contact's saved address if you only have a name.",
                mapOf("query" to prop("string", "Person's name or nickname")),
                listOf("query"),
            ),
        )
        put(
            fn(
                "make_call",
                "Initiate a phone call to a person or phone number. The app will show a confirmation button before dialing. $appHelp Third-party apps open the conversation for the user to tap call.",
                mapOf(
                    "recipient_name" to prop("string", "Display name of the person to call"),
                    "phone_number" to prop("string", "Phone number to dial (or leave empty to resolve from recipient_name)"),
                    "app" to prop("string", "Optional calling app id; omit for the system dialer", appIds.ifEmpty { null }),
                ),
                listOf("recipient_name"),
            ),
        )
        put(
            fn(
                "send_sms",
                "Send a text message to a person or phone number. The app will show a confirmation card with the exact recipient and text before sending. $appHelp",
                mapOf(
                    "recipient_name" to prop("string", "Display name of the recipient"),
                    "phone_number" to prop("string", "Phone number (optional if recipient_name matches a contact)"),
                    "message" to prop("string", "Exact message text"),
                    "app" to prop("string", "Optional messaging app id; omit for the default SMS app", appIds.ifEmpty { null }),
                ),
                listOf("recipient_name", "message"),
            ),
        )

        put(
            fn(
                "draft_email",
                "Open the user's email app with a pre-filled draft to a contact or email address.",
                mapOf(
                    "recipient_name" to prop("string", "Person's name (if email not known, look up via lookup_contact)"),
                    "to_email" to prop("string", "Recipient email address"),
                    "subject" to prop("string", "Email subject line"),
                    "body" to prop("string", "Email body text"),
                ),
                listOf("subject", "body"),
            ),
        )

        // Calendar (Android CalendarContract -> covers DAVx5 Nextcloud + Google Calendars)
        put(
            fn(
                "list_calendar_events",
                "List calendar events across all visible phone calendars (including DAVx5 Nextcloud and Google calendars) for a date range.",
                mapOf(
                    "start_iso" to prop("string", "Start date/time in ISO-8601 local format e.g. 2026-11-27T00:00:00"),
                    "end_iso" to prop("string", "End date/time in ISO-8601 local format e.g. 2026-11-28T23:59:59"),
                ),
                listOf("start_iso", "end_iso"),
            ),
        )
        put(
            fn(
                "add_calendar_event",
                "Create a new calendar event in the phone's calendar provider (synced via DAVx5).",
                mapOf(
                    "title" to prop("string", "Event title"),
                    "start_iso" to prop("string", "Start time in ISO-8601 local format e.g. 2026-11-28T14:00:00"),
                    "end_iso" to prop("string", "End time in ISO-8601 local format (defaults to +60 minutes)"),
                    "all_day" to prop("boolean", "True for all-day event"),
                    "location" to prop("string", "Optional event location"),
                    "description" to prop("string", "Optional notes"),
                    "calendar_name" to prop("string", "Optional target calendar name; defaults to user's preferred calendar"),
                    "reminder_minutes" to prop("integer", "Optional alert minutes before start (e.g. 15)"),
                ),
                listOf("title", "start_iso"),
            ),
        )
        put(
            fn(
                "delete_calendar_event",
                "Delete a calendar event from the phone's calendar provider (synced via DAVx5). Pass event_id from list_calendar_events/add_calendar_event, or pass title to find and delete it.",
                mapOf(
                    "event_id" to prop("integer", "Event ID returned by list_calendar_events or add_calendar_event"),
                    "title" to prop("string", "Event title to search and delete if event_id is not known"),
                    "start_iso" to prop("string", "Optional search range start ISO date"),
                    "end_iso" to prop("string", "Optional search range end ISO date"),
                ),
            ),
        )
        put(
            fn(
                "update_calendar_event",
                "Update or reschedule an existing calendar event (title, start/end time, or location).",
                mapOf(
                    "event_id" to prop("integer", "Event ID if known"),
                    "title" to prop("string", "Current title to find the event if event_id is unknown"),
                    "new_title" to prop("string", "New event title (optional)"),
                    "new_start_iso" to prop("string", "New start ISO-8601 local date/time (optional)"),
                    "new_end_iso" to prop("string", "New end ISO-8601 local date/time (optional)"),
                    "new_location" to prop("string", "New location (optional)"),
                ),
            ),
        )

        // Weather (Open-Meteo, no Google/API key)
        put(
            fn(
                "get_weather",
                "Get current weather and 3-day forecast using privacy-respecting Open-Meteo. Omit location to use the phone's coarse location.",
                mapOf("location" to prop("string", "Optional city or place name")),
            ),
        )

        // Notes (Joplin Server / Joplin App / Nextcloud Notes / Local On-Device)
        put(
            fn(
                "add_note",
                "Save a new note to the user's configured notes backend (Joplin by default).",
                mapOf(
                    "title" to prop("string", "Short note title"),
                    "body" to prop("string", "Note content in plain text or Markdown"),
                    "notebook" to prop("string", "Optional notebook / category name"),
                ),
                listOf("title", "body"),
            ),
        )
        put(
            fn(
                "search_notes",
                "Search or list recent notes from the user's configured notes backend (Joplin / Nextcloud Notes / Local).",
                mapOf("query" to prop("string", "Optional keyword to filter notes; omit for recent notes")),
            ),
        )

        // Alarms & Timers (Google Clock / default Clock via AlarmClock intents)
        put(
            fn(
                "set_alarm",
                "Set an alarm in the phone's Clock app (e.g. Google Clock).",
                mapOf(
                    "hour" to prop("integer", "24-hour clock hour (0-23)"),
                    "minute" to prop("integer", "Minute (0-59)"),
                    "label" to prop("string", "Optional alarm label"),
                ),
                listOf("hour", "minute"),
            ),
        )
        put(
            fn(
                "dismiss_alarm",
                "Dismiss an existing alarm at a specific time in the Clock app.",
                mapOf(
                    "hour" to prop("integer", "24-hour clock hour (0-23)"),
                    "minute" to prop("integer", "Minute (0-59)"),
                ),
                listOf("hour", "minute"),
            ),
        )
        put(
            fn(
                "set_timer",
                "Start a countdown timer that rings reliably (its own exact alarm, works while locked/Doze). " +
                    "Convert the user's duration to seconds yourself, e.g. 'a few minutes' = 180.",
                mapOf(
                    "seconds" to prop("integer", "Duration in seconds"),
                    "label" to prop("string", "Optional timer label"),
                ),
                listOf("seconds"),
            ),
        )
        put(
            fn(
                "cancel_timer",
                "Cancel the running countdown timer(s).",
                emptyMap(),
            ),
        )

        // Maps / navigation
        put(
            fn(
                "navigate_to",
                "Find a place or address (using OpenStreetMap Nominatim) and open it for navigation in the user's default maps app (or the Maps App selected in Settings).",
                mapOf(
                    "destination" to prop("string", "Address, place name, or business name to route to"),
                    "mode" to prop("string", "Travel mode", listOf("driving", "walking", "transit", "bicycle")),
                ),
                listOf("destination"),
            ),
        )

        // Device controls
        put(
            fn(
                "set_flashlight",
                "Turn the phone's rear flashlight torch on or off.",
                mapOf("on" to prop("boolean", "True to turn on, false to turn off")),
                listOf("on"),
            ),
        )
        put(
            fn(
                "open_app",
                "Open an installed app on the phone by name.",
                mapOf("app_name" to prop("string", "App name e.g. Signal, Firefox, HERE WeGo, Tasks")),
                listOf("app_name"),
            ),
        )
        put(
            fn(
                "media_control",
                "Control currently playing media on the phone.",
                mapOf("action" to prop("string", "Playback command", listOf("play_pause", "play", "pause", "next", "previous", "stop"))),
                listOf("action"),
            ),
        )
        put(
            fn(
                "play_music",
                "Play music in the user's configured music app (Apple Music by default). Pass a search query for a song, artist, album, playlist, or genre, plus the type when known. Omit the query to just start playing/resume.",
                mapOf(
                    "query" to prop("string", "Song, artist, album, playlist, or genre to play"),
                    "artist" to prop("string", "Optional artist name"),
                    "album" to prop("string", "Optional album name"),
                    "title" to prop("string", "Optional exact song title"),
                    "type" to prop("string", "What the query refers to", listOf("any", "song", "artist", "album", "playlist", "genre")),
                ),
            ),
        )
        put(
            fn(
                "play_podcast",
                "Play a podcast in the user's configured podcast app (AntennaPod by default) by show or episode name. Omit the query to resume the current/latest episode in the queue.",
                mapOf("query" to prop("string", "Podcast show or episode name; omit to resume playback")),
            ),
        )
        put(
            fn(
                "set_dnd",
                "Turn Android Do Not Disturb on or off.",
                mapOf("enabled" to prop("boolean", "True to enable Do Not Disturb, false to turn it off")),
                listOf("enabled"),
            ),
        )
        put(
            fn(
                "set_volume",
                "Set phone volume percentage for a specific audio stream (media, ring, alarm, notification, call).",
                mapOf(
                    "stream" to prop("string", "Audio stream", listOf("media", "ring", "alarm", "notification", "call")),
                    "percent" to prop("integer", "Volume percentage 0-100"),
                ),
                listOf("stream", "percent"),
            ),
        )
        put(
            fn(
                "open_settings_panel",
                "Open a phone quick-settings panel (wifi, bluetooth, volume, brightness).",
                mapOf("panel" to prop("string", "Panel name", listOf("wifi", "bluetooth", "volume", "brightness"))),
                listOf("panel"),
            ),
        )
        put(
            fn(
                "take_photo",
                "Open the phone camera to take a photo so the user can ask a visual question about what they are looking at.",
                emptyMap(),
            ),
        )

        // Notifications / Messages
        if (includeNotifications) {
            put(
                fn(
                    "list_recent_messages",
                    "Read recent unread messaging notifications held in memory on the phone (SMS, Signal, etc.).",
                    mapOf("sender_filter" to prop("string", "Optional sender name to filter by")),
                ),
            )
            put(
                fn(
                    "reply_to_message",
                    "Reply directly to a recent incoming message notification using Android inline reply. Shows a confirmation card before sending.",
                    mapOf(
                        "notification_key" to prop("string", "The notification key returned by list_recent_messages"),
                        "reply_text" to prop("string", "Exact reply message to send"),
                    ),
                    listOf("notification_key", "reply_text"),
                ),
            )
        }

        // Nextcloud Reminders (CalDAV VTODO -> syncs directly with Tasks.org via DAVx5)
        if (includeNextcloud) {
            put(
                fn(
                    "list_reminders",
                    "List open tasks/reminders from Nextcloud CalDAV (synced to Tasks.org via DAVx5).",
                    mapOf("list_name" to prop("string", "Optional task list name; omit for default list")),
                ),
            )
            put(
                fn(
                    "add_reminder",
                    "Add a new reminder/task to Nextcloud CalDAV (VTODO) so it syncs straight into Tasks.org.",
                    mapOf(
                        "title" to prop("string", "Reminder title"),
                        "due_iso" to prop("string", "Optional due date/time in ISO-8601 local format e.g. 2026-11-28T09:00:00"),
                        "notes" to prop("string", "Optional description"),
                        "list_name" to prop("string", "Optional Nextcloud task list name"),
                    ),
                    listOf("title"),
                ),
            )
            put(
                fn(
                    "complete_reminder",
                    "Mark a Nextcloud reminder/task as completed by title or UID.",
                    mapOf(
                        "query" to prop("string", "Exact UID or partial title of the reminder to complete"),
                        "list_name" to prop("string", "Optional task list name"),
                    ),
                    listOf("query"),
                ),
            )
        }

        // Home Assistant
        if (includeHomeAssistant) {
            put(
                fn(
                    "ha_list_entities",
                    "Search Home Assistant devices/entities and their current states (lights, switches, climate, locks, covers, sensors, media players, scenes, scripts).",
                    mapOf(
                        "query" to prop("string", "Optional keyword to filter by friendly name or entity_id, e.g. 'kitchen' or 'thermostat'"),
                        "domain" to prop("string", "Optional HA domain filter, e.g. light, switch, climate, lock, cover, sensor, scene, script"),
                    ),
                ),
            )
            put(
                fn(
                    "ha_call_service",
                    "Call a Home Assistant service to control a smart home device, scene, or script.",
                    mapOf(
                        "domain" to prop("string", "HA service domain, e.g. light, switch, climate, cover, lock, scene, script, media_player"),
                        "service" to prop("string", "Service name, e.g. turn_on, turn_off, toggle, set_temperature, lock, unlock"),
                        "entity_id" to prop("string", "Exact HA entity ID, e.g. light.living_room. For several lights use comma-separated IDs from ha_list_entities. Required for lock-screen control; never guess."),
                        "data_json" to prop("string", "Optional JSON object of extra service fields, e.g. {\"brightness_pct\": 50}"),
                    ),
                    listOf("domain", "service"),
                ),
            )
        }

        // Private SearXNG web search
        if (includeSearxng) {
            put(
                fn(
                    "web_search",
                    "Search the web privately through the user's SearXNG instance.",
                    mapOf("query" to prop("string", "Search query")),
                    listOf("query"),
                ),
            )
        }
    }
}
