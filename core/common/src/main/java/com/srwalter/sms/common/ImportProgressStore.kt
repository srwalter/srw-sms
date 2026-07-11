package com.srwalter.sms.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide import progress for UI (SMS history import).
 * Updated by [SmsImportHelper]; observed by Compose.
 */
data class ImportProgress(
    val isRunning: Boolean = false,
    /** Rows scanned from the provider cursor so far. */
    val processed: Int = 0,
    /** Total rows in the import query, if known. */
    val total: Int? = null,
    /** Messages newly written to Room this run. */
    val imported: Int = 0,
) {
    val fraction: Float?
        get() {
            val t = total ?: return null
            if (t <= 0) return 1f
            return (processed.toFloat() / t.toFloat()).coerceIn(0f, 1f)
        }
}

object ImportProgressStore {
    private val _progress = MutableStateFlow(ImportProgress())
    val progress: StateFlow<ImportProgress> = _progress.asStateFlow()

    fun start(total: Int?) {
        _progress.value = ImportProgress(isRunning = true, processed = 0, total = total, imported = 0)
    }

    fun update(processed: Int, imported: Int, total: Int? = _progress.value.total) {
        _progress.update {
            it.copy(
                isRunning = true,
                processed = processed,
                imported = imported,
                total = total,
            )
        }
    }

    fun finish(imported: Int) {
        val total = _progress.value.total
        _progress.value = ImportProgress(
            isRunning = false,
            processed = total ?: _progress.value.processed,
            total = total,
            imported = imported,
        )
    }

    fun clear() {
        _progress.value = ImportProgress()
    }
}
