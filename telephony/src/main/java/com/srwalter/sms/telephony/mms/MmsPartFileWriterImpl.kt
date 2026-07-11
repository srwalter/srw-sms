package com.srwalter.sms.telephony.mms

import android.content.Context
import com.srwalter.sms.domain.ports.MmsPartFileWriter
import com.srwalter.sms.domain.ports.ParsedMmsPart
import com.srwalter.sms.model.AttachmentDraft

class MmsPartFileWriterImpl(
    private val context: Context,
) : MmsPartFileWriter {
    override fun writeParts(parts: List<ParsedMmsPart>): List<AttachmentDraft> =
        MmsPartStore.writeParts(context, parts)
}
