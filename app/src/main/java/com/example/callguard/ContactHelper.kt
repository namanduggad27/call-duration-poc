package com.example.callguard

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Resolves and manages contacts using Android's native Contacts Provider.
 * - Uses a non-null sentinel inside ConcurrentHashMap (never inserts null values).
 * - Safely handles unsaved numbers, unavailable details, and denied permissions.
 * - Supports async IO lookups, multi-number details, favourites, and account-safe CRUD.
 * - Cache is cleared automatically on contact modifications (via CallGuardApp ContentObserver).
 */
object ContactHelper {

    data class ContactDetails(
        val name: String,
        val photoUri: String? = null,
    )

    data class LabeledNumber(
        val number: String,
        val type: Int = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
    ) {
        fun typeLabel(): String = when (type) {
            ContactsContract.CommonDataKinds.Phone.TYPE_HOME -> "Home"
            ContactsContract.CommonDataKinds.Phone.TYPE_WORK -> "Work"
            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE -> "Mobile"
            else -> "Other"
        }
    }

    data class ContactItem(
        val id: String,
        val name: String,
        val phoneNumber: String,
        val photoUri: String? = null,
        val isStarred: Boolean = false,
        val allNumbers: List<LabeledNumber> = emptyList(),
        val lookupKey: String? = null,
    )

    data class FullContactDetail(
        val id: String,
        val name: String,
        val photoUri: String? = null,
        val isStarred: Boolean = false,
        val numbers: List<LabeledNumber> = emptyList(),
        val primaryRawContactId: Long? = null,
        val accountName: String? = null,
        val accountType: String? = null,
        val lookupKey: String? = null,
    )

    private val noContactSentinel = ContactDetails(name = "")
    private val cache = ConcurrentHashMap<String, ContactDetails>()

    fun getCachedContact(phoneNumber: String?): ContactDetails? {
        val normalized = normalizeCacheKey(phoneNumber) ?: return null
        val entry = cache[normalized] ?: return null
        return entry.takeUnless { it === noContactSentinel }
    }

    suspend fun getContactAsync(context: Context, phoneNumber: String?): ContactDetails? =
        withContext(Dispatchers.IO) { getContact(context, phoneNumber) }

    suspend fun getStarredContactsAsync(context: Context): List<ContactItem> =
        withContext(Dispatchers.IO) { getStarredContacts(context) }

    suspend fun searchContactsAsync(context: Context, query: String): List<ContactItem> =
        withContext(Dispatchers.IO) { searchContacts(context, query) }

    suspend fun getAllContactsAsync(context: Context): List<ContactItem> =
        withContext(Dispatchers.IO) { getAllContacts(context) }

    suspend fun getContactDetailAsync(context: Context, contactId: String): FullContactDetail? =
        withContext(Dispatchers.IO) { getContactDetail(context, contactId) }

    suspend fun resolveContactDetailAsync(
        context: Context,
        lookupKey: String?,
        contactId: String?,
        phoneNumber: String?,
    ): FullContactDetail? = withContext(Dispatchers.IO) {
        if (!lookupKey.isNullOrBlank()) {
            getContactDetailByLookupKey(context, lookupKey)?.let { return@withContext it }
        }
        if (!contactId.isNullOrBlank()) {
            getContactDetail(context, contactId)?.let { return@withContext it }
        }
        if (!phoneNumber.isNullOrBlank() && !PhoneNumberNormalizer.isPrivateOrUnavailable(phoneNumber)) {
            findContactIdByNumber(context, phoneNumber)?.let { id ->
                getContactDetail(context, id)?.let { return@withContext it }
            }
        }
        null
    }

    internal fun normalizeCacheKey(phoneNumber: String?): String? {
        return PhoneNumberNormalizer.normalize(phoneNumber)
    }

    internal fun putCachedForTest(key: String, value: ContactDetails?) {
        cache[key] = value ?: noContactSentinel
    }

    internal fun hasCacheEntryForTest(key: String): Boolean = cache.containsKey(key)

    fun hasWritePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    fun getContact(context: Context, phoneNumber: String?): ContactDetails? {
        val normalized = normalizeCacheKey(phoneNumber) ?: return null
        cache[normalized]?.let { cached ->
            return cached.takeUnless { it === noContactSentinel }
        }

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        var details: ContactDetails? = null
        try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber),
            )
            val projection = arrayOf(
                ContactsContract.PhoneLookup.DISPLAY_NAME,
                ContactsContract.PhoneLookup.PHOTO_URI,
                ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
            )

            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    val highResIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_URI)
                    val thumbIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)

                    val name = if (nameIdx != -1) cursor.getString(nameIdx) else null
                    val photoUri = if (highResIdx != -1 && !cursor.isNull(highResIdx)) {
                        cursor.getString(highResIdx)
                    } else if (thumbIdx != -1 && !cursor.isNull(thumbIdx)) {
                        cursor.getString(thumbIdx)
                    } else {
                        null
                    }
                    if (!name.isNullOrBlank()) {
                        details = ContactDetails(name = name, photoUri = photoUri)
                    }
                }
            }
            cache[normalized] = details ?: noContactSentinel
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "Error resolving contact: ${e.javaClass.simpleName}")
        }

        return details
    }

    /** Retrieves all unique device/Google contacts alphabetically, collecting multiple numbers per contact. */
    fun getAllContacts(context: Context): List<ContactItem> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        val byId = LinkedHashMap<String, ContactItem>()
        val numbersById = LinkedHashMap<String, MutableList<LabeledNumber>>()
        try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.STARRED,
            )
            val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} COLLATE NOCASE ASC"

            context.contentResolver.query(uri, projection, null, null, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val lookupIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
                val starIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)

                while (cursor.moveToNext()) {
                    val id = if (idIdx != -1) cursor.getString(idIdx) ?: "" else ""
                    val lookup = if (lookupIdx != -1) cursor.getString(lookupIdx) else null
                    val name = if (nameIdx != -1) cursor.getString(nameIdx) ?: "Unknown" else "Unknown"
                    val number = if (numIdx != -1) cursor.getString(numIdx) ?: "" else ""
                    val type = if (typeIdx != -1) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    val photo = if (photoIdx != -1) cursor.getString(photoIdx) else null
                    val starred = if (starIdx != -1) cursor.getInt(starIdx) == 1 else false

                    if (id.isBlank() || number.isBlank()) continue
                    val nums = numbersById.getOrPut(id) { mutableListOf() }
                    if (nums.none { PhoneNumberNormalizer.matches(it.number, number) }) {
                        nums.add(LabeledNumber(number, type))
                    }
                    if (!byId.containsKey(id)) {
                        byId[id] = ContactItem(
                            id = id,
                            name = name,
                            phoneNumber = number,
                            photoUri = photo,
                            isStarred = starred,
                            lookupKey = lookup,
                        )
                    }
                }
            }
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "Error listing contacts: ${e.javaClass.simpleName}")
        }

        return byId.values.map { item ->
            item.copy(allNumbers = numbersById[item.id].orEmpty())
        }
    }

    fun getContactDetailByLookupKey(context: Context, lookupKey: String): FullContactDetail? {
        if (lookupKey.isBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        return try {
            val lookupUri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_LOOKUP_URI, Uri.encode(lookupKey))
            var contactId: String? = null
            context.contentResolver.query(
                lookupUri,
                arrayOf(ContactsContract.Contacts._ID),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) contactId = c.getString(0)
            }
            contactId?.let { getContactDetail(context, it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun findContactIdByNumber(context: Context, phoneNumber: String): String? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        return try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(phoneNumber),
            )
            var foundId: String? = null
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.CONTACT_ID),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) foundId = c.getString(0)
            }
            foundId
        } catch (_: Exception) {
            null
        }
    }

    fun getContactDetail(context: Context, contactId: String): FullContactDetail? {
        if (contactId.isBlank()) return null
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }

        var name = "Unknown"
        var photoUri: String? = null
        var starred = false
        var lookupKey: String? = null
        val numbers = mutableListOf<LabeledNumber>()
        var rawContactId: Long? = null
        var accountName: String? = null
        var accountType: String? = null

        try {
            val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId.toLong())
            context.contentResolver.query(
                contactUri,
                arrayOf(
                    ContactsContract.Contacts.DISPLAY_NAME,
                    ContactsContract.Contacts.PHOTO_URI,
                    ContactsContract.Contacts.STARRED,
                    ContactsContract.Contacts.LOOKUP_KEY,
                ),
                null,
                null,
                null,
            )?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0) ?: "Unknown"
                    photoUri = c.getString(1)
                    starred = c.getInt(2) == 1
                    lookupKey = c.getString(3)
                } else {
                    return null
                }
            }

            // Pick a single raw contact (respecting its storage account) for safe updates.
            context.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.RawContacts._ID,
                    ContactsContract.RawContacts.ACCOUNT_NAME,
                    ContactsContract.RawContacts.ACCOUNT_TYPE,
                ),
                "${ContactsContract.RawContacts.CONTACT_ID} = ? AND ${ContactsContract.RawContacts.DELETED} = 0",
                arrayOf(contactId),
                null,
            )?.use { rc ->
                if (rc.moveToFirst()) {
                    rawContactId = rc.getLong(0)
                    accountName = rc.getString(1)
                    accountType = rc.getString(2)
                }
            }

            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.TYPE,
                ),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                arrayOf(contactId),
                null,
            )?.use { pc ->
                while (pc.moveToNext()) {
                    val num = pc.getString(0) ?: continue
                    val type = pc.getInt(1)
                    val norm = PiiMasker.normalizeDigits(num)
                    if (numbers.none { PiiMasker.normalizeDigits(it.number) == norm }) {
                        numbers.add(LabeledNumber(num, type))
                    }
                }
            }
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "Error loading contact detail: ${e.javaClass.simpleName}")
            return null
        }

        return FullContactDetail(
            id = contactId,
            name = name,
            photoUri = photoUri,
            isStarred = starred,
            numbers = numbers,
            primaryRawContactId = rawContactId,
            accountName = accountName,
            accountType = accountType,
            lookupKey = lookupKey,
        )
    }

    fun getStarredContacts(context: Context): List<ContactItem> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        val list = mutableListOf<ContactItem>()
        val seen = mutableSetOf<String>()
        try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.STARRED,
            )
            val selection = "${ContactsContract.CommonDataKinds.Phone.STARRED} = 1"
            val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"

            context.contentResolver.query(uri, projection, selection, null, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)

                while (cursor.moveToNext()) {
                    val id = if (idIdx != -1) cursor.getString(idIdx) else ""
                    val name = if (nameIdx != -1) cursor.getString(nameIdx) else "Unknown"
                    val number = if (numIdx != -1) cursor.getString(numIdx) else ""
                    val photo = if (photoIdx != -1) cursor.getString(photoIdx) else null

                    val dedupeKey = if (id.isNotBlank()) "id_$id" else name.trim().lowercase()
                    if (number.isNotBlank() && seen.add(dedupeKey)) {
                        list.add(ContactItem(id = id, name = name, phoneNumber = number, photoUri = photo, isStarred = true))
                    }
                }
            }
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "Error querying starred contacts: ${e.javaClass.simpleName}")
        }
        return list
    }

    fun searchContacts(context: Context, query: String): List<ContactItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        val list = mutableListOf<ContactItem>()
        val seen = mutableSetOf<String>()
        try {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
                ContactsContract.CommonDataKinds.Phone.STARRED,
            )
            val selection =
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR " +
                    "${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
            val pattern = "%$trimmed%"
            val selectionArgs = arrayOf(pattern, pattern)
            val sortOrder = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"

            context.contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val photoIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
                val starIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)

                while (cursor.moveToNext() && list.size < 50) {
                    val id = if (idIdx != -1) cursor.getString(idIdx) else ""
                    val name = if (nameIdx != -1) cursor.getString(nameIdx) else "Unknown"
                    val number = if (numIdx != -1) cursor.getString(numIdx) else ""
                    val photo = if (photoIdx != -1) cursor.getString(photoIdx) else null
                    val starred = if (starIdx != -1) cursor.getInt(starIdx) == 1 else false

                    val key = "$name|$number"
                    if (number.isNotBlank() && seen.add(key)) {
                        list.add(ContactItem(id = id, name = name, phoneNumber = number, photoUri = photo, isStarred = starred))
                    }
                }
            }
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "Error searching contacts: ${e.javaClass.simpleName}")
        }
        return list
    }

    // ---- Account-Safe Contact CRUD (requires WRITE_CONTACTS) ------------------------------

    fun setStarred(context: Context, contactId: String, starred: Boolean): Boolean {
        if (!hasWritePermission(context)) return false
        return try {
            val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId.toLong())
            val values = ContentValues().apply {
                put(ContactsContract.Contacts.STARRED, if (starred) 1 else 0)
            }
            val updated = context.contentResolver.update(uri, values, null, null) > 0
            if (updated) clearCache()
            updated
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "setStarred failed: ${e.javaClass.simpleName}")
            false
        }
    }

    fun deleteContact(context: Context, contactId: String): Boolean {
        if (!hasWritePermission(context)) return false
        return try {
            val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId.toLong())
            val deleted = context.contentResolver.delete(uri, null, null) > 0
            if (deleted) clearCache()
            deleted
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "deleteContact failed: ${e.javaClass.simpleName}")
            false
        }
    }

    fun createContact(
        context: Context,
        name: String,
        numbers: List<LabeledNumber>,
        isStarred: Boolean,
    ): Boolean {
        if (!hasWritePermission(context) || name.isBlank() || numbers.isEmpty()) return false
        return try {
            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .withValue(ContactsContract.RawContacts.STARRED, if (isStarred) 1 else 0)
                    .build(),
            )
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name.trim())
                    .build(),
            )
            for (item in numbers) {
                if (item.number.isBlank()) continue
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, item.number.trim())
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, item.type)
                        .build(),
                )
            }
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            clearCache()
            true
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "createContact failed: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * Updates ONLY the targeted raw contact (respecting its existing account storage),
     * leaving unrelated raw contacts on the same aggregated contact untouched.
     */
    fun updateRawContact(
        context: Context,
        rawContactId: Long,
        contactId: String,
        name: String,
        numbers: List<LabeledNumber>,
        isStarred: Boolean,
    ): Boolean {
        if (!hasWritePermission(context) || name.isBlank() || numbers.isEmpty()) return false
        return try {
            val ops = ArrayList<ContentProviderOperation>()
            // Update structured name on this raw contact only.
            ops.add(
                ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                        arrayOf(rawContactId.toString(), ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE),
                    )
                    .build(),
            )
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name.trim())
                    .build(),
            )
            // Replace phone rows on THIS raw contact only.
            ops.add(
                ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.RAW_CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                        arrayOf(rawContactId.toString(), ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE),
                    )
                    .build(),
            )
            for (item in numbers) {
                if (item.number.isBlank()) continue
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                        .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, item.number.trim())
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, item.type)
                        .build(),
                )
            }
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            setStarred(context, contactId, isStarred)
            clearCache()
            true
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "updateRawContact failed: ${e.javaClass.simpleName}")
            false
        }
    }

    fun clearCache() {
        cache.clear()
    }
}
