package app.voxa.assistant.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Email
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import androidx.core.content.ContextCompat

data class ContactResult(
    val id: Long,
    val displayName: String,
    val phones: List<Pair<String, String>>, // label -> number
    val emails: List<String>,
)

/**
 * Queries Android's ContactsContract (which includes Nextcloud CardDAV contacts synced by DAVx5).
 */
object ContactsHelper {
    fun hasPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun search(ctx: Context, query: String, maxResults: Int = 5): List<ContactResult> {
        if (!hasPermission(ctx)) return emptyList()
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()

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

        val scored = names.entries.mapNotNull { (id, name) ->
            val low = name.lowercase()
            val nicks = nicknames[id].orEmpty().map { it.lowercase() }
            val score = when {
                low == q || q in nicks -> 100
                low.startsWith(q) || nicks.any { it.startsWith(q) } -> 80
                low.split(Regex("\\s+")).any { it == q } -> 75
                low.contains(q) || nicks.any { it.contains(q) } -> 60
                q.split(Regex("\\s+")).all { term -> term in low } -> 50
                else -> 0
            }
            if (score > 0) Triple(id, name, score) else null
        }.sortedByDescending { it.third }.take(maxResults)

        if (scored.isEmpty()) return emptyList()

        val ids = scored.map { it.first }
        val phones = HashMap<Long, MutableList<Pair<String, String>>>()
        val emails = HashMap<Long, MutableList<String>>()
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

        return scored.map { (id, name, _) ->
            ContactResult(
                id = id,
                displayName = name,
                phones = phones[id].orEmpty(),
                emails = emails[id].orEmpty(),
            )
        }
    }

    private fun digitsOnly(s: String): String = s.filter { it.isDigit() }
}
