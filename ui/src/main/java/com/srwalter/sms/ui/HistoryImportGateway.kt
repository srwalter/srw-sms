package com.srwalter.sms.ui

import com.srwalter.sms.common.ImportDefaults

/**
 * App-layer bridge for opt-in history import (avoids ui → data WorkManager edge at compile time
 * via Hilt binding in :app).
 */
interface HistoryImportGateway {
    fun startImport(maxMessages: Int? = ImportDefaults.DEFAULT_MESSAGE_LIMIT)

    suspend fun isImportPromptDone(): Boolean

    suspend fun markImportPromptDone()
}
