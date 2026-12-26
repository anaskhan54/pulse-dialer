package com.anas.pulsedialer

import android.content.Context
import android.icu.text.Transliterator
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import com.anas.pulsedialer.t9.T9Engine
import com.anas.pulsedialer.ui.AvatarLoader
import com.anas.pulsedialer.ui.networkPart
import com.anas.pulsedialer.ui.sanitizeDialInput
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Loads phone numbers from the contacts provider on a background thread,
 * publishes an immutable snapshot, and pushes the index into the native T9
 * engine. Lookups are O(1) by normalized number.
 */
class ContactStore(private val context: Context) {
    @Volatile
    var contacts: List<Contact> = emptyList()
        private set

    @Volatile
    private var byNumber: Map<String, Contact> = emptyMap()

    @Volatile
    private var loaded = false

    // Main thread only.
    private var loading = false
    private var observing = false

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            load(force = true)
        }
    }

    init {
        registerObserver()
    }

    /** Fails until READ_CONTACTS is granted, so it is retried after each successful load. */
    private fun registerObserver() {
        if (observing) return
        try {
            context.contentResolver.registerContentObserver(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI, true, observer
            )
            observing = true
        } catch (_: Exception) {
        }
    }

    fun isLoaded() = loaded

    fun addListener(l: () -> Unit) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun load(force: Boolean = false) {
        if ((loaded || loading) && !force) return
        loading = true
        executor.execute {
            val list = ArrayList<Contact>(1024)
            try {
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Phone._ID,
                    ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                    ContactsContract.CommonDataKinds.Phone.LABEL,
                )
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    projection, null, null, null
                )?.use { c ->
                    val iRow = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone._ID)
                    val iContact = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val iName = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val iNumber = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val iType = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.TYPE)
                    val iLabel = c.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.LABEL)
                    while (c.moveToNext()) {
                        val number = c.getString(iNumber)?.trim().orEmpty()
                        if (number.isEmpty()) continue
                        val normalized = normalizeNumber(number)
                        if (normalized.isEmpty()) continue
                        val name = c.getString(iName)?.trim().takeUnless { it.isNullOrEmpty() } ?: number
                        list.add(
                            Contact(
                                rowId = c.getLong(iRow),
                                contactId = c.getLong(iContact),
                                name = name,
                                number = number,
                                type = c.getInt(iType),
                                label = c.getString(iLabel),
                                normalized = normalized,
                            )
                        )
                    }
                }
            } catch (_: SecurityException) {
                // Permission not granted yet; leave the previous snapshot in place.
                main.post { loading = false }
                return@execute
            } catch (_: Exception) {
                main.post { loading = false }
                return@execute
            }

            list.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

            // The provider can return the same phone number twice (e.g. once per
            // account). Keep one row per name and number, so that different people
            // sharing a number are all listed.
            val unique = ArrayList<Contact>(list.size)
            val seen = HashSet<String>(list.size * 2 + 16)
            for (ct in list) {
                if (seen.add(ct.name.lowercase() + "|" + sanitizeDialInput(ct.number))) unique.add(ct)
            }

            val map = HashMap<String, Contact>(unique.size * 2 + 16)
            for (ct in unique) {
                map.putIfAbsent(ct.normalized, ct)
                if (ct.normalized.length > 10) {
                    map.putIfAbsent(ct.normalized.takeLast(10), ct)
                }
            }

            val t9Names = unique.map { latinName(it.name) }
            val t9Numbers = unique.map { it.normalized }

            main.post {
                contacts = unique
                byNumber = map
                loaded = true
                loading = false
                registerObserver()
                // Photos may have changed along with the contacts.
                AvatarLoader.invalidate()
                // Update the native T9 index and notify listeners in the same main-thread
                // turn so a keypad search can never pair new native indices with an old list.
                T9Engine.setContacts(t9Names, t9Numbers)
                listeners.forEach { it.invoke() }
            }
        }
    }

    fun lookup(rawNumber: String?): Contact? {
        val n = normalizeNumber(rawNumber.orEmpty())
        if (n.isEmpty()) return null
        val map = byNumber
        map[n]?.let { return it }
        if (n.length > 10) map[n.takeLast(10)]?.let { return it }
        return null
    }

    fun lookupName(rawNumber: String?): String? = lookup(rawNumber)?.name

    companion object {
        /** Digits of the dialled number, ignoring pauses and extensions. */
        fun normalizeNumber(raw: String): String =
            networkPart(sanitizeDialInput(raw)).filter { it in '0'..'9' }

        private val toLatin: Transliterator? by lazy {
            try {
                Transliterator.getInstance("Any-Latin; Latin-ASCII")
            } catch (_: Exception) {
                null
            }
        }

        /** Latin spelling used for T9, so accented and non-Latin names can be typed. */
        private fun latinName(name: String): String =
            if (name.all { it.code < 128 }) name else toLatin?.transliterate(name) ?: name
    }
}
