package com.srwalter.sms

import android.util.Log
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.MessageRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * Throttled Contacts observer → re-link thread titles/photos/folders (PR9).
 */
class ContactRefreshCoordinator(
    private val contactRepository: ContactRepository,
    private val messageRepository: MessageRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @OptIn(FlowPreview::class)
    fun start() {
        if (job != null) return
        job = scope.launch {
            contactRepository.observeContactLinkage()
                .debounce(1_500)
                .collectLatest {
                    try {
                        val n = messageRepository.refreshContactLinks { addr ->
                            contactRepository.resolve(addr)
                        }
                        Log.i(TAG, "contact refresh updated $n threads")
                    } catch (t: Throwable) {
                        Log.w(TAG, "contact refresh failed", t)
                    }
                }
        }
    }

    companion object {
        private const val TAG = "ContactRefresh"
    }
}
