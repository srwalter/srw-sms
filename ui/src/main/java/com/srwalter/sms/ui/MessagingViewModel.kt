package com.srwalter.sms.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.srwalter.sms.common.ImportProgress
import com.srwalter.sms.common.ImportProgressStore
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.SaveRuleResult
import com.srwalter.sms.domain.ports.SpamRuleRepository
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.SpamRule
import com.srwalter.sms.model.ThreadSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

/**
 * UI view model depends only on domain ports.
 * SmsSender is provided via optional callback interface to avoid ui → telephony edge.
 */
interface SmsSendGateway {
    fun segmentCount(body: String, subscriptionId: Int = -1): Int
    suspend fun sendText(address: String, body: String, subscriptionId: Int, messageId: Long): Result<Int>
    suspend fun insertSentProvider(address: String, body: String, timestamp: Long, subscriptionId: Int): Pair<Long?, Long?>
}

@HiltViewModel
class MessagingViewModel @Inject constructor(
    private val messageRepository: MessageRepository,
    private val spamRuleRepository: SpamRuleRepository,
    private val spamClassifier: SpamClassifier,
    private val smsSendGateway: Provider<SmsSendGateway>,
) : ViewModel() {

    val spamRules: StateFlow<List<SpamRule>> = spamRuleRepository.observeRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val importProgress: StateFlow<ImportProgress> = ImportProgressStore.progress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ImportProgress())

    fun threads(folder: Folder): Flow<List<ThreadSummary>> =
        messageRepository.observeThreads(folder)

    fun messages(threadId: Long): Flow<List<Message>> =
        messageRepository.observeMessages(threadId)

    fun thread(threadId: Long): Flow<ThreadSummary?> = flow {
        emit(messageRepository.getThread(threadId))
        messageRepository.observeMessages(threadId).collect {
            emit(messageRepository.getThread(threadId))
        }
    }

    fun segmentCount(body: String): Int =
        if (body.isEmpty()) 1 else smsSendGateway.get().segmentCount(body)

    fun sendSms(address: String, body: String, onDone: (Long?) -> Unit) {
        viewModelScope.launch {
            val ts = System.currentTimeMillis()
            val key = Idempotency.smsKey(
                subscriptionId = -1,
                originatingAddress = address,
                serviceCenter = null,
                timestampMillis = ts,
                body = body,
                pduBlobSha256OrEmpty = "",
                format = "out",
            )
            val draft = OutboundMessageDraft(
                idempotencyKey = key,
                address = address.trim(),
                body = body,
                timestamp = ts,
                subscriptionId = -1,
                status = MessageStatus.SENDING,
            )
            val msg = messageRepository.upsertOutbound(draft)
            val provider = smsSendGateway.get().insertSentProvider(address.trim(), body, ts, -1)
            val send = smsSendGateway.get().sendText(address.trim(), body, -1, msg.id)
            if (send.isFailure) {
                // leave as SENDING/FAILED — status update minimal for skeleton
            }
            onDone(msg.threadId)
        }
    }

    fun notSpam(threadId: Long) {
        viewModelScope.launch {
            val t = messageRepository.getThread(threadId) ?: return@launch
            // sticky override to contacts/inbox without full participant load: prefer CONTACTS if display known
            val folder = if (t.displayName.isNotBlank() && t.displayName != t.normalizedAddressKey) {
                Folder.CONTACTS
            } else {
                Folder.INBOX
            }
            messageRepository.setFolderOverride(threadId, folder)
        }
    }

    fun moveTo(threadId: Long, folder: Folder) {
        viewModelScope.launch {
            messageRepository.setFolderOverride(threadId, folder)
        }
    }

    fun addSpamRule(name: String, pattern: String, onError: (String?) -> Unit) {
        viewModelScope.launch {
            val result = spamRuleRepository.save(
                SpamRule(
                    name = name.ifBlank { pattern.take(24) },
                    pattern = pattern,
                    target = MatchTarget.BODY,
                    enabled = true,
                    orderIndex = spamRules.value.size,
                    caseInsensitive = true,
                    createdAt = System.currentTimeMillis(),
                ),
            )
            when (result) {
                is SaveRuleResult.Ok -> {
                    spamClassifier.replaceRules(spamRuleRepository.getEnabledRulesOrdered())
                    onError(null)
                }
                is SaveRuleResult.Error -> onError(result.message)
            }
        }
    }
}
