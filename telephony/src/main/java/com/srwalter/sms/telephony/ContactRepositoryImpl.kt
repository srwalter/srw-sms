package com.srwalter.sms.telephony

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.ContactSuggestion
import com.srwalter.sms.domain.ports.ResolvedContact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext

class ContactRepositoryImpl(
    private val context: Context,
) : ContactRepository {

    override suspend fun resolve(address: String): ResolvedContact? = withContext(Dispatchers.IO) {
        if (address.isBlank()) return@withContext null
        try {
            val uri = Uri.withAppendedPath(
                ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                Uri.encode(address),
            )
            context.contentResolver.query(
                uri,
                arrayOf(
                    ContactsContract.PhoneLookup._ID,
                    ContactsContract.PhoneLookup.DISPLAY_NAME,
                    ContactsContract.PhoneLookup.PHOTO_URI,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1)
                    val photo = cursor.getString(2)
                    return@withContext ResolvedContact(id, name, photo)
                }
            }
        } catch (_: SecurityException) {
            // READ_CONTACTS denied
        } catch (_: Exception) {
        }
        null
    }

    override suspend fun search(query: String, limit: Int): List<ContactSuggestion> =
        withContext(Dispatchers.IO) {
            val q = query.trim()
            if (q.isEmpty() || limit <= 0) return@withContext emptyList()
            try {
                val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(q))
                // Dedupe by digits of number so same contact/number isn't listed twice.
                val byNumber = LinkedHashMap<String, ContactSuggestion>()
                context.contentResolver.query(
                    uri,
                    arrayOf(
                        Phone.CONTACT_ID,
                        Phone.DISPLAY_NAME,
                        Phone.NUMBER,
                        Phone.TYPE,
                        Phone.LABEL,
                    ),
                    null,
                    null,
                    "${Phone.DISPLAY_NAME} ASC",
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(Phone.CONTACT_ID)
                    val nameIdx = cursor.getColumnIndex(Phone.DISPLAY_NAME)
                    val numIdx = cursor.getColumnIndex(Phone.NUMBER)
                    val typeIdx = cursor.getColumnIndex(Phone.TYPE)
                    val labelIdx = cursor.getColumnIndex(Phone.LABEL)
                    while (cursor.moveToNext() && byNumber.size < limit) {
                        val number = if (numIdx >= 0) cursor.getString(numIdx)?.trim().orEmpty() else ""
                        if (number.isEmpty()) continue
                        val key = number.filter { it.isDigit() || it == '+' }.ifEmpty { number }
                        if (key in byNumber) continue
                        val contactId = if (idIdx >= 0) cursor.getLong(idIdx) else 0L
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else ""
                        val type = if (typeIdx >= 0) cursor.getInt(typeIdx) else Phone.TYPE_OTHER
                        val custom = if (labelIdx >= 0) cursor.getString(labelIdx) else null
                        val typeLabel = Phone.getTypeLabel(context.resources, type, custom)?.toString()
                        byNumber[key] = ContactSuggestion(
                            contactId = contactId,
                            displayName = name.ifBlank { number },
                            number = number,
                            typeLabel = typeLabel,
                        )
                    }
                }
                byNumber.values.toList()
            } catch (_: SecurityException) {
                emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }

    override fun observeContactLinkage(): Flow<Unit> = callbackFlow {
        val observer = object : android.database.ContentObserver(android.os.Handler(context.mainLooper)) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        try {
            context.contentResolver.registerContentObserver(
                ContactsContract.Contacts.CONTENT_URI,
                true,
                observer,
            )
        } catch (_: SecurityException) {
        }
        awaitClose {
            try {
                context.contentResolver.unregisterContentObserver(observer)
            } catch (_: Exception) {
            }
        }
    }.debounce(1_000)
}
