package com.srwalter.sms.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide import progress for UI (SMS + MMS history import).
 * Updated by [SmsImportHelper] / MMS import; observed by Compose.
 */
data class ImportProgress(
    val isRunning: Boolean = false,
    /** Current phase label for the banner (e.g. "SMS", "MMS"). */
    val phase: String = "SMS",
    /** Rows scanned in the current phase. */
    val processed: Int = 0,
    /** Total rows in the current phase, if known. */
    val total: Int? = null,
    /** Messages newly written to Room this run (all phases). */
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

    fun start(total: Int?, phase: String = "SMS") {
        _progress.value = ImportProgress(
            isRunning = true,
            phase = phase,
            processed = 0,
            total = total,
            imported = 0,
        )
    }

    /** Start a new phase (e.g. MMS after SMS) without resetting [imported] total. */
    fun beginPhase(phase: String, total: Int?, importedSoFar: Int = _progress.value.imported) {
        _progress.value = ImportProgress(
            isRunning = true,
            phase = phase,
            processed = 0,
            total = total,
            imported = importedSoFar,
        )
    }

    fun update(
        processed: Int,
        imported: Int,
        total: Int? = _progress.value.total,
        phase: String = _progress.value.phase,
    ) {
        _progress.update {
            it.copy(
                isRunning = true,
                phase = phase,
                processed = processed,
                imported = imported,
                total = total,
            )
        }
    }

    fun finish(imported: Int) {
        val prev = _progress.value
        _progress.value = ImportProgress(
            isRunning = false,
            phase = prev.phase,
            processed = prev.total ?: prev.processed,
            total = prev.total,
            imported = imported,
        )
    }

    fun clear() {
        _progress.value = ImportProgress()
    }
}
