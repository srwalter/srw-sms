package com.srwalter.sms.data

import com.srwalter.sms.data.db.AppMetaEntity
import com.srwalter.sms.data.db.SrwSmsDatabase
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class MmsFeatureFlagsImpl(
    private val db: SrwSmsDatabase,
) : MmsFeatureFlags {

    private val enabledFlow = MutableStateFlow(false)
    private val mutex = Mutex()
    @Volatile private var loaded = false

    private suspend fun ensureLoaded() {
        if (loaded) return
        mutex.withLock {
            if (loaded) return
            enabledFlow.value = db.appMetaDao().get(KEY) == "1"
            loaded = true
        }
    }

    override fun isMmsEnabled(): Boolean {
        if (!loaded) {
            runBlocking { ensureLoaded() }
        }
        return enabledFlow.value
    }

    override suspend fun setMmsEnabled(enabled: Boolean) {
        ensureLoaded()
        db.appMetaDao().put(AppMetaEntity(KEY, if (enabled) "1" else "0"))
        enabledFlow.value = enabled
    }

    override fun observeMmsEnabled(): Flow<Boolean> =
        enabledFlow.asStateFlow().onStart { ensureLoaded() }

    companion object {
        const val KEY = "mms_enabled"
    }
}
