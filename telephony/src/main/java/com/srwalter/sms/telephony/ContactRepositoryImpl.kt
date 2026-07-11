package com.srwalter.sms.telephony

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import com.srwalter.sms.domain.ports.ContactRepository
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
