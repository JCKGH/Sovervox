package app.sovervox.assistant.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredPostal
import android.provider.ContactsContract.Data
import androidx.core.content.ContextCompat
import java.text.Normalizer

enum class MatchConfidence {
    /** Exact match (ignoring case & accents, e.g. "Cafe" -> "Café"), or exact first/last name or nickname. */
    HIGH,
    /** Fuzzy / phonetic / minor spelling difference — confirm with user before dialing/texting if ambiguous. */
    FUZZY,
}

data class ContactAddress(val label: String, val formatted: String)

data class ContactResult(
    val id: Long,
    val displayName: String,
    val phones: List<Pair<String, String>>, // label -> number
    val emails: List<String>,
    val addresses: List<ContactAddress> = emptyList(),
    val score: Int = 100,
    val confidence: MatchConfidence = MatchConfidence.HIGH,
)

/**
 * Queries Android's ContactsContract (which includes Nextcloud CardDAV contacts synced by DAVx5)
 * with Unicode diacritic folding ("Cafe" == "Café"), token matching, and Damerau-Levenshtein
 * fuzzy fallback so spoken STT transcriptions reliably find accented or slightly misspelled names.
 */
object ContactsHelper {
    private val COMBINING_MARKS = Regex("\\p{Mn}+")

    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Fold accents/diacritics, punctuation, and case: "Café" -> "cafe", "Café-École" -> "cafe ecole". */
    internal fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.trim(), Normalizer.Form.NFD)
        return COMBINING_MARKS.replace(decomposed, "")
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /** Compute similarity score (0..100) and confidence between a query and a contact's name + nicknames. */
    internal fun scoreCandidate(rawQuery: String, displayName: String, nicknames: List<String> = emptyList()): Pair<Int, MatchConfidence> {
        val q = normalize(rawQuery)
        if (q.isEmpty()) return 0 to MatchConfidence.FUZZY
        val name = normalize(displayName)
        val nicks = nicknames.map(::normalize).filter { it.isNotEmpty() }
        val nameTokens = name.split(' ').filter { it.isNotEmpty() }
        val queryTokens = q.split(' ').filter { it.isNotEmpty() }

        // Exact full name or exact nickname (accent-folded) -> HIGH confidence
        if (name == q || q in nicks) return 100 to MatchConfidence.HIGH
        // Exact first/last word match (e.g. "Cafe" matches "Café Fixture") -> HIGH confidence
        if (queryTokens.size == 1 && nameTokens.any { it == q }) return 92 to MatchConfidence.HIGH
        // All query words appear as exact words in contact name -> HIGH confidence
        if (queryTokens.size > 1 && queryTokens.all { qt -> nameTokens.any { it == qt } }) return 90 to MatchConfidence.HIGH
        // Starts-with full name or nickname
        if (name.startsWith(q) || nicks.any { it.startsWith(q) }) return 82 to MatchConfidence.HIGH
        // Substring match
        if (name.contains(q) || nicks.any { it.contains(q) }) return 70 to MatchConfidence.FUZZY
        // All query words are substrings
        if (queryTokens.size > 1 && queryTokens.all { it in name }) return 65 to MatchConfidence.FUZZY

        // Fuzzy edit distance against full name, nicknames, and individual name tokens
        var bestFuzzy = 0
        val candidates = buildList {
            add(name)
            addAll(nicks)
            if (queryTokens.size == 1) addAll(nameTokens)
        }
        for (cand in candidates) {
            if (cand.isEmpty()) continue
            val dist = editDistance(q, cand)
            val maxLen = maxOf(q.length, cand.length)
            val maxAllowed = when {
                maxLen <= 4 -> 1
                maxLen <= 8 -> 2
                else -> 3
            }
            if (dist <= maxAllowed) {
                val sim = (((maxLen - dist).toFloat() / maxLen.toFloat()) * 72f).toInt().coerceIn(35, 72)
                if (sim > bestFuzzy) bestFuzzy = sim
            }
            // Phonetic skeleton match (catches Cafe/Cafi, Foto/Photo, Codelet/Kodelet)
            val qSkel = phoneticSkeleton(q)
            val cSkel = phoneticSkeleton(cand)
            if (qSkel.length >= 3 && qSkel == cSkel) {
                bestFuzzy = maxOf(bestFuzzy, 68)
            }
        }
        // Multi-word fuzzy (every query token matches some name token within edit distance 1-2)
        if (bestFuzzy == 0 && queryTokens.size > 1 && nameTokens.isNotEmpty()) {
            val allMatch = queryTokens.all { qt ->
                nameTokens.any { nt -> editDistance(qt, nt) <= if (maxOf(qt.length, nt.length) <= 4) 1 else 2 }
            }
            if (allMatch) bestFuzzy = 60
        }
        return bestFuzzy to MatchConfidence.FUZZY
    }

    internal fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost,
                )
            }
            System.arraycopy(curr, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }

    private fun cleanAddressPart(value: String?): String =
        value?.replace(Regex("\\s+"), " ")?.trim().orEmpty()

    /**
     * Builds one navigable address string from ContactsContract StructuredPostal columns. DAVx5 and
     * some cloud providers leave FORMATTED_ADDRESS empty and only fill the component columns, while
     * others supply only a preformatted address, so accept either.
     */
    internal fun formatPostalAddress(
        formatted: String?,
        street: String?,
        poBox: String?,
        neighborhood: String?,
        city: String?,
        region: String?,
        postcode: String?,
        country: String?,
    ): String {
        cleanAddressPart(formatted).takeIf { it.isNotEmpty() }?.let { return it }
        val parts = buildList {
            val streetLine = listOf(cleanAddressPart(street), cleanAddressPart(poBox))
                .filter { it.isNotEmpty() }
                .joinToString(", ")
            if (streetLine.isNotEmpty()) add(streetLine)
            cleanAddressPart(neighborhood).takeIf { it.isNotEmpty() }?.let(::add)
            val cityLine = buildList {
                cleanAddressPart(city).takeIf { it.isNotEmpty() }?.let(::add)
                val regionPostcode = listOf(cleanAddressPart(region), cleanAddressPart(postcode))
                    .filter { it.isNotEmpty() }
                    .joinToString(" ")
                if (regionPostcode.isNotEmpty()) add(regionPostcode)
            }.joinToString(", ")
            if (cityLine.isNotEmpty()) add(cityLine)
            cleanAddressPart(country).takeIf { it.isNotEmpty() }?.let(::add)
        }
        return parts.joinToString(", ")
    }

    private fun phoneticSkeleton(s: String): String {
        val clean = s.replace(" ", "")
        if (clean.isEmpty()) return ""
        val sb = StringBuilder()
        val mapped = clean
            .replace("ph", "f")
            .replace("ck", "k")
            .replace("qu", "k")
            .replace("c", "k")
            .replace("z", "s")
            .replace("y", "i")
        sb.append(mapped[0])
        for (i in 1 until mapped.length) {
            val ch = mapped[i]
            if (ch in "aeiouh") continue
            if (sb.isEmpty() || sb.last() != ch) sb.append(ch)
        }
        return sb.toString()
    }

    fun search(ctx: Context, query: String, maxResults: Int = 5): List<ContactResult> {
        if (!hasPermission(ctx)) return emptyList()
        if (normalize(query).isEmpty()) return emptyList()

        val cr = ctx.contentResolver
        val names = LinkedHashMap<Long, String>()
        cr.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
            null,
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val name = c.getString(1)?.trim()
                if (!name.isNullOrEmpty()) names[id] = name
            }
        }

        val nicknames = HashMap<Long, MutableList<String>>()
        cr.query(
            Data.CONTENT_URI,
            arrayOf(Data.CONTACT_ID, Nickname.NAME),
            "${Data.MIMETYPE} = ?",
            arrayOf(Nickname.CONTENT_ITEM_TYPE),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val nick = c.getString(1)?.trim()
                if (!nick.isNullOrEmpty()) nicknames.getOrPut(id) { mutableListOf() } += nick
            }
        }

        data class Scored(val id: Long, val name: String, val score: Int, val conf: MatchConfidence)

        val scored = names.entries.mapNotNull { (id, name) ->
            val (score, conf) = scoreCandidate(query, name, nicknames[id].orEmpty())
            if (score > 0) Scored(id, name, score, conf) else null
        }.sortedByDescending { it.score }.take(maxResults)

        if (scored.isEmpty()) return emptyList()

        val ids = scored.map { it.id }
        val phones = HashMap<Long, MutableList<Pair<String, String>>>()
        val emails = HashMap<Long, MutableList<String>>()
        val addresses = HashMap<Long, MutableList<ContactAddress>>()
        val placeholders = ids.joinToString(",") { "?" }
        val sel = "${Data.CONTACT_ID} IN ($placeholders) AND ${Data.MIMETYPE} IN (?, ?)"
        val args = ids.map { it.toString() } + listOf(Phone.CONTENT_ITEM_TYPE, Email.CONTENT_ITEM_TYPE)

        cr.query(
            Data.CONTENT_URI,
            arrayOf(Data.CONTACT_ID, Data.MIMETYPE, Data.DATA1, Data.DATA2, Data.DATA3),
            sel,
            args.toTypedArray(),
            "${Data.IS_SUPER_PRIMARY} DESC, ${Data._ID}",
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val mime = c.getString(1)
                val value = c.getString(2)?.trim() ?: continue
                if (value.isEmpty()) continue
                when (mime) {
                    Phone.CONTENT_ITEM_TYPE -> {
                        val type = if (c.isNull(3)) Phone.TYPE_OTHER else c.getInt(3)
                        val label = Phone.getTypeLabel(ctx.resources, type, c.getString(4)).toString()
                        val list = phones.getOrPut(id) { mutableListOf() }
                        if (list.none { digitsOnly(it.second) == digitsOnly(value) }) {
                            list += label to value
                        }
                    }
                    Email.CONTENT_ITEM_TYPE -> {
                        val list = emails.getOrPut(id) { mutableListOf() }
                        if (value !in list) list += value
                    }
                }
            }
        }

        val addressArgs = ids.map { it.toString() } +
            listOf(StructuredPostal.CONTENT_ITEM_TYPE, "vnd.android.cursor.item/postal-address")
        cr.query(
            Data.CONTENT_URI,
            arrayOf(
                Data.CONTACT_ID,
                Data.DATA1, // formatted address
                Data.DATA2, // type (HOME / WORK / OTHER)
                Data.DATA3, // custom label
                Data.DATA4, // street
                Data.DATA5, // PO box
                Data.DATA6, // neighborhood
                Data.DATA7, // city
                Data.DATA8, // region / state
                Data.DATA9, // postcode
                Data.DATA10, // country
            ),
            "${Data.CONTACT_ID} IN ($placeholders) AND ${Data.MIMETYPE} IN (?, ?)",
            addressArgs.toTypedArray(),
            "${Data.IS_SUPER_PRIMARY} DESC, ${Data._ID}",
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val type = if (c.isNull(2)) StructuredPostal.TYPE_OTHER else c.getInt(2)
                val customLabel = c.getString(3)
                val label = runCatching {
                    StructuredPostal.getTypeLabel(ctx.resources, type, customLabel).toString()
                }.getOrDefault("Address").ifBlank { "Address" }
                val formatted = formatPostalAddress(
                    formatted = c.getString(1),
                    street = c.getString(4),
                    poBox = c.getString(5),
                    neighborhood = c.getString(6),
                    city = c.getString(7),
                    region = c.getString(8),
                    postcode = c.getString(9),
                    country = c.getString(10),
                )
                if (formatted.isEmpty()) continue
                val list = addresses.getOrPut(id) { mutableListOf() }
                if (list.none { it.formatted.equals(formatted, ignoreCase = true) }) {
                    list += ContactAddress(label = label, formatted = formatted)
                }
            }
        }

        return scored.map { s ->
            ContactResult(
                id = s.id,
                displayName = s.name,
                phones = phones[s.id].orEmpty(),
                emails = emails[s.id].orEmpty(),
                addresses = addresses[s.id].orEmpty(),
                score = s.score,
                confidence = s.conf,
            )
        }
    }

    /** Tool-result JSON for lookup_contact: names, match confidence, phone/email and labeled postal addresses. */
    internal fun lookupJson(matches: List<ContactResult>): String = org.json.JSONArray().apply {
        matches.forEach { c ->
            put(
                org.json.JSONObject().apply {
                    put("name", c.displayName)
                    put("match_confidence", c.confidence.name.lowercase())
                    put("match_score", c.score)
                    put("phones", org.json.JSONArray(c.phones.map { "${it.first}: ${it.second}" }))
                    if (c.emails.isNotEmpty()) put("emails", org.json.JSONArray(c.emails))
                    if (c.addresses.isNotEmpty()) {
                        put("addresses", org.json.JSONArray().apply {
                            c.addresses.forEach { a ->
                                put(org.json.JSONObject().apply {
                                    put("label", a.label)
                                    put("address", a.formatted)
                                })
                            }
                        })
                    }
                },
            )
        }
    }.toString()

    private fun digitsOnly(s: String): String = s.filter { it.isDigit() }
}
