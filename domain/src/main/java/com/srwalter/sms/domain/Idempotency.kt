package com.srwalter.sms.domain

import java.security.MessageDigest

object Idempotency {
    fun smsKey(
        subscriptionId: Int,
        originatingAddress: String,
        serviceCenter: String?,
        timestampMillis: Long,
        body: String,
        pduBlobSha256OrEmpty: String,
        format: String = "3gpp",
    ): String {
        val material = listOf(
            subscriptionId.toString(),
            originatingAddress,
            serviceCenter.orEmpty(),
            timestampMillis.toString(),
            body,
            pduBlobSha256OrEmpty,
            format,
        ).joinToString("|")
        return sha256Hex(material)
    }

    fun mmsKey(
        transactionId: String,
        contentLocation: String,
        pduSha256OrEmpty: String,
        subscriptionId: Int,
    ): String {
        val material = listOf(
            "mms",
            subscriptionId.toString(),
            transactionId,
            contentLocation,
            pduSha256OrEmpty,
        ).joinToString("|")
        return sha256Hex(material)
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))
}
