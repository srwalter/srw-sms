package com.srwalter.sms.telephony.mms

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.util.Log
import com.srwalter.sms.domain.ports.MmsProviderInsertResult
import com.srwalter.sms.domain.ports.TelephonyMmsWriter
import com.srwalter.sms.model.AttachmentDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Dual-write MMS into Telephony provider (PR14 inbox / PR15 outbox).
 */
class TelephonyMmsWriterImpl(
    private val context: Context,
) : TelephonyMmsWriter {

    override suspend fun insertOutbox(
        recipients: List<String>,
        subject: String?,
        body: String,
        timestampMs: Long,
        subscriptionId: Int,
        parts: List<AttachmentDraft>,
    ): MmsProviderInsertResult = withContext(Dispatchers.IO) {
        try {
            val threadId = try {
                if (recipients.size == 1) {
                    Telephony.Threads.getOrCreateThreadId(context, recipients.first())
                } else {
                    Telephony.Threads.getOrCreateThreadId(context, HashSet(recipients))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "getOrCreateThreadId failed", t)
                null
            }

            val msgValues = ContentValues().apply {
                put(Telephony.Mms.THREAD_ID, threadId)
                put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_OUTBOX)
                put(Telephony.Mms.READ, 1)
                put(Telephony.Mms.SEEN, 1)
                put(Telephony.Mms.DATE, timestampMs / 1000L)
                put(Telephony.Mms.DATE_SENT, timestampMs / 1000L)
                put(Telephony.Mms.MESSAGE_TYPE, MESSAGE_TYPE_SEND_REQ)
                put(Telephony.Mms.MMS_VERSION, MMS_VERSION_1_2)
                put(Telephony.Mms.MESSAGE_CLASS, "personal")
                put(Telephony.Mms.PRIORITY, PRIORITY_NORMAL)
                put(Telephony.Mms.READ_REPORT, 0)
                put(Telephony.Mms.REPORT_ALLOWED, 0)
                put(
                    Telephony.Mms.MESSAGE_SIZE,
                    parts.sumOf { it.sizeBytes }.coerceAtLeast(body.length.toLong()),
                )
                put(Telephony.Mms.SUBJECT, subject.orEmpty())
                put(Telephony.Mms.SUBJECT_CHARSET, CHARSET_UTF8)
                put(Telephony.Mms.CONTENT_TYPE, "application/vnd.wap.multipart.related")
                put(Telephony.Mms.TRANSACTION_ID, "srw-out-${System.currentTimeMillis()}")
                if (subscriptionId >= 0) {
                    put(Telephony.Mms.SUBSCRIPTION_ID, subscriptionId)
                }
            }

            val msgUri = context.contentResolver.insert(Telephony.Mms.Outbox.CONTENT_URI, msgValues)
                ?: context.contentResolver.insert(Telephony.Mms.CONTENT_URI, msgValues)
                ?: return@withContext MmsProviderInsertResult(
                    null, threadId, emptyList(), false, "mms outbox insert null",
                )
            val mmsId = msgUri.lastPathSegment?.toLongOrNull()
                ?: return@withContext MmsProviderInsertResult(
                    null, threadId, emptyList(), false, "bad mms id",
                )

            recipients.forEach { insertAddr(mmsId, it, TYPE_TO) }

            val partIds = mutableListOf<Long>()
            if (body.isNotBlank()) {
                insertTextPart(mmsId, body)?.let { partIds += it }
            }
            parts.forEachIndexed { index, part ->
                if (part.contentType.startsWith("text/") && body.isNotBlank()) return@forEachIndexed
                insertBinaryPart(mmsId, part, index)?.let { partIds += it }
            }

            MmsProviderInsertResult(mmsId, threadId, partIds, success = true)
        } catch (t: Throwable) {
            Log.w(TAG, "insertOutbox MMS failed", t)
            MmsProviderInsertResult(null, null, emptyList(), false, t.message)
        }
    }

    override suspend fun insertInbox(
        address: String,
        subject: String?,
        body: String,
        timestampMs: Long,
        subscriptionId: Int,
        parts: List<AttachmentDraft>,
        recipients: List<String>,
    ): MmsProviderInsertResult = withContext(Dispatchers.IO) {
        try {
            val threadPeers = recipients.ifEmpty { listOf(address) }.filter { it.isNotBlank() }
            val threadId = try {
                if (threadPeers.size == 1) {
                    Telephony.Threads.getOrCreateThreadId(context, threadPeers.first())
                } else {
                    Telephony.Threads.getOrCreateThreadId(context, HashSet(threadPeers))
                }
            } catch (t: Throwable) {
                Log.w(TAG, "getOrCreateThreadId failed", t)
                null
            }

            val msgValues = ContentValues().apply {
                put(Telephony.Mms.THREAD_ID, threadId)
                put(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX)
                put(Telephony.Mms.READ, 0)
                put(Telephony.Mms.SEEN, 0)
                put(Telephony.Mms.DATE, timestampMs / 1000L)
                put(Telephony.Mms.DATE_SENT, timestampMs / 1000L)
                put(Telephony.Mms.MESSAGE_TYPE, MESSAGE_TYPE_RETRIEVE_CONF)
                put(Telephony.Mms.MMS_VERSION, MMS_VERSION_1_2)
                put(Telephony.Mms.MESSAGE_CLASS, "personal")
                put(Telephony.Mms.PRIORITY, PRIORITY_NORMAL)
                put(Telephony.Mms.READ_REPORT, 0)
                put(Telephony.Mms.REPORT_ALLOWED, 0)
                put(Telephony.Mms.RESPONSE_STATUS, 0)
                put(Telephony.Mms.MESSAGE_SIZE, parts.sumOf { it.sizeBytes }.coerceAtLeast(body.length.toLong()))
                put(Telephony.Mms.SUBJECT, subject.orEmpty())
                put(Telephony.Mms.SUBJECT_CHARSET, CHARSET_UTF8)
                put(Telephony.Mms.CONTENT_TYPE, "application/vnd.wap.multipart.related")
                put(Telephony.Mms.CONTENT_LOCATION, "")
                put(Telephony.Mms.TRANSACTION_ID, "srw-${System.currentTimeMillis()}")
                if (subscriptionId >= 0) {
                    put(Telephony.Mms.SUBSCRIPTION_ID, subscriptionId)
                }
            }

            val msgUri = context.contentResolver.insert(Telephony.Mms.Inbox.CONTENT_URI, msgValues)
                ?: return@withContext MmsProviderInsertResult(
                    providerMmsId = null,
                    providerThreadId = threadId,
                    partIds = emptyList(),
                    success = false,
                    errorMessage = "mms insert null uri",
                )
            val mmsId = msgUri.lastPathSegment?.toLongOrNull()
                ?: return@withContext MmsProviderInsertResult(
                    null,
                    threadId,
                    emptyList(),
                    false,
                    "bad mms id",
                )

            // From address
            insertAddr(mmsId, address, TYPE_FROM)
            // Other recipients as To (group roster)
            threadPeers.filter { !it.equals(address, ignoreCase = true) }.forEach { peer ->
                insertAddr(mmsId, peer, TYPE_TO)
            }

            val partIds = mutableListOf<Long>()
            // text body part first when present
            if (body.isNotBlank()) {
                insertTextPart(mmsId, body)?.let { partIds += it }
            }
            parts.forEachIndexed { index, part ->
                if (part.contentType.startsWith("text/") && body.isNotBlank()) {
                    // already have body part
                    return@forEachIndexed
                }
                insertBinaryPart(mmsId, part, index)?.let { partIds += it }
            }

            MmsProviderInsertResult(
                providerMmsId = mmsId,
                providerThreadId = threadId,
                partIds = partIds,
                success = true,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "insertInbox MMS failed", t)
            MmsProviderInsertResult(null, null, emptyList(), false, t.message)
        }
    }

    private fun insertAddr(mmsId: Long, address: String, type: Int) {
        try {
            val values = ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, mmsId)
                put(Telephony.Mms.Addr.ADDRESS, address)
                put(Telephony.Mms.Addr.TYPE, type)
                put(Telephony.Mms.Addr.CHARSET, CHARSET_UTF8)
            }
            context.contentResolver.insert(
                Uri.parse("content://mms/$mmsId/addr"),
                values,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "insertAddr failed", t)
        }
    }

    private fun insertTextPart(mmsId: Long, body: String): Long? {
        return try {
            val values = ContentValues().apply {
                put(Telephony.Mms.Part.MSG_ID, mmsId)
                put(Telephony.Mms.Part.SEQ, 0)
                put(Telephony.Mms.Part.CONTENT_TYPE, "text/plain")
                put(Telephony.Mms.Part.NAME, "body.txt")
                put(Telephony.Mms.Part.CONTENT_ID, "<text_0>")
                put(Telephony.Mms.Part.CONTENT_LOCATION, "body.txt")
                put(Telephony.Mms.Part.CHARSET, CHARSET_UTF8)
                put(Telephony.Mms.Part.TEXT, body)
            }
            val uri = context.contentResolver.insert(
                Uri.parse("content://mms/$mmsId/part"),
                values,
            )
            uri?.lastPathSegment?.toLongOrNull()
        } catch (t: Throwable) {
            Log.w(TAG, "insertTextPart failed", t)
            null
        }
    }

    private fun insertBinaryPart(mmsId: Long, part: AttachmentDraft, index: Int): Long? {
        return try {
            val values = ContentValues().apply {
                put(Telephony.Mms.Part.MSG_ID, mmsId)
                put(Telephony.Mms.Part.SEQ, index + 1)
                put(Telephony.Mms.Part.CONTENT_TYPE, part.contentType)
                put(Telephony.Mms.Part.NAME, part.fileName)
                put(Telephony.Mms.Part.CONTENT_ID, "<part_$index>")
                put(Telephony.Mms.Part.CONTENT_LOCATION, part.fileName)
                if (part.contentType.startsWith("text/")) {
                    put(Telephony.Mms.Part.CHARSET, CHARSET_UTF8)
                    put(Telephony.Mms.Part.TEXT, File(part.localPath).readText(Charsets.UTF_8))
                }
            }
            val uri = context.contentResolver.insert(
                Uri.parse("content://mms/$mmsId/part"),
                values,
            ) ?: return null
            val partId = uri.lastPathSegment?.toLongOrNull()
            if (!part.contentType.startsWith("text/")) {
                val file = File(part.localPath)
                if (file.exists()) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                }
            }
            partId
        } catch (t: Throwable) {
            Log.w(TAG, "insertBinaryPart failed", t)
            null
        }
    }

    companion object {
        private const val TAG = "TelephonyMmsWriter"
        private const val MESSAGE_TYPE_RETRIEVE_CONF = 132 // 0x84
        private const val MESSAGE_TYPE_SEND_REQ = 128 // 0x80
        private const val MMS_VERSION_1_2 = 0x12
        private const val PRIORITY_NORMAL = 129
        private const val CHARSET_UTF8 = 106
        private const val TYPE_FROM = 137 // 0x89
        private const val TYPE_TO = 151 // 0x97
    }
}
