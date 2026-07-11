package com.srwalter.sms.telephony

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.srwalter.sms.domain.ports.ProviderInsertResult
import com.srwalter.sms.domain.ports.TelephonySmsWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class TelephonySmsWriterImpl(
    private val context: Context,
) : TelephonySmsWriter {

    override suspend fun insertInbox(
        address: String,
        body: String,
        timestamp: Long,
        subscriptionId: Int,
    ): ProviderInsertResult = withContext(Dispatchers.IO) {
        try {
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, timestamp)
                put(Telephony.Sms.DATE_SENT, timestamp)
                put(Telephony.Sms.READ, 0)
                put(Telephony.Sms.SEEN, 0)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                if (subscriptionId >= 0) {
                    put(Telephony.Sms.SUBSCRIPTION_ID, subscriptionId)
                }
            }
            val uri = context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
            val id = uri?.lastPathSegment?.toLongOrNull()
            val threadId = queryThreadId(address)
            ProviderInsertResult(
                providerSmsId = id,
                providerThreadId = threadId,
                success = id != null,
                errorMessage = if (id == null) "insert returned null uri" else null,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "insertInbox failed", t)
            ProviderInsertResult(null, null, success = false, errorMessage = t.message)
        }
    }

    override suspend fun insertSent(
        address: String,
        body: String,
        timestamp: Long,
        subscriptionId: Int,
    ): ProviderInsertResult = withContext(Dispatchers.IO) {
        try {
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, address)
                put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, timestamp)
                put(Telephony.Sms.READ, 1)
                put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_SENT)
                if (subscriptionId >= 0) {
                    put(Telephony.Sms.SUBSCRIPTION_ID, subscriptionId)
                }
            }
            val uri = context.contentResolver.insert(Telephony.Sms.Sent.CONTENT_URI, values)
            val id = uri?.lastPathSegment?.toLongOrNull()
            ProviderInsertResult(
                providerSmsId = id,
                providerThreadId = queryThreadId(address),
                success = id != null,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "insertSent failed", t)
            ProviderInsertResult(null, null, false, t.message)
        }
    }

    override suspend fun markRead(providerSmsId: Long, read: Boolean) {
        withContext(Dispatchers.IO) {
            try {
                val values = ContentValues().apply {
                    put(Telephony.Sms.READ, if (read) 1 else 0)
                    put(Telephony.Sms.SEEN, if (read) 1 else 0)
                }
                context.contentResolver.update(
                    Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, providerSmsId.toString()),
                    values,
                    null,
                    null,
                )
            } catch (t: Throwable) {
                Log.w(TAG, "markRead failed", t)
            }
        }
    }

    override suspend fun delete(providerSmsId: Long): Boolean = withContext(Dispatchers.IO) {
        try {
            val n = context.contentResolver.delete(
                Uri.withAppendedPath(Telephony.Sms.CONTENT_URI, providerSmsId.toString()),
                null,
                null,
            )
            n > 0
        } catch (t: Throwable) {
            Log.w(TAG, "delete failed", t)
            false
        }
    }

    private fun queryThreadId(address: String): Long? {
        return try {
            Telephony.Threads.getOrCreateThreadId(context, address)
        } catch (t: Throwable) {
            Log.w(TAG, "getOrCreateThreadId failed", t)
            null
        }
    }

    companion object {
        private const val TAG = "TelephonySmsWriter"
    }
}
