package com.srwalter.sms.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.srwalter.sms.common.ImportDefaults
import com.srwalter.sms.common.ImportProgress
import com.srwalter.sms.common.ImportProgressStore
import com.srwalter.sms.common.PhoneNormalize
import com.srwalter.sms.domain.DownloadMmsUseCase
import com.srwalter.sms.domain.FolderNotificationConfig
import com.srwalter.sms.domain.Idempotency
import com.srwalter.sms.domain.MarkReadUseCase
import com.srwalter.sms.domain.MmsDownloadFeedback
import com.srwalter.sms.domain.MmsSizeLimits
import com.srwalter.sms.domain.NotificationPolicyEngine
import com.srwalter.sms.domain.RecipientField
import com.srwalter.sms.domain.SendMmsUseCase
import com.srwalter.sms.domain.SpamClassifier
import com.srwalter.sms.domain.ports.ContactRepository
import com.srwalter.sms.domain.ports.ContactSuggestion
import com.srwalter.sms.domain.ports.MessageRepository
import com.srwalter.sms.domain.ports.MmsFeatureFlags
import com.srwalter.sms.domain.ports.MmsPendingRepository
import com.srwalter.sms.domain.ports.MmsSendResult
import com.srwalter.sms.domain.ports.NotificationPrefsRepository
import com.srwalter.sms.domain.ports.SaveRuleResult
import com.srwalter.sms.domain.ports.SmsRoleController
import com.srwalter.sms.domain.ports.SpamRuleRepository
import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.AttachmentDraft
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.MatchTarget
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageStatus
import com.srwalter.sms.model.MmsPending
import com.srwalter.sms.model.MmsPendingStatus
import com.srwalter.sms.model.OutboundMessageDraft
import com.srwalter.sms.model.Participant
import com.srwalter.sms.model.SpamRule
import com.srwalter.sms.model.ThreadSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider

interface SmsSendGateway {
    fun segmentCount(body: String, subscriptionId: Int = -1): Int
    suspend fun sendText(address: String, body: String, subscriptionId: Int, messageId: Long): Result<Int>
    suspend fun insertSentProvider(address: String, body: String, timestamp: Long, subscriptionId: Int): Pair<Long?, Long?>
}

interface SpamReclassifyGateway {
    fun enqueueReclassify()
}

@HiltViewModel
class MessagingViewModel @Inject constructor(
    private val messageRepository: MessageRepository,
    private val spamRuleRepository: SpamRuleRepository,
    private val spamClassifier: SpamClassifier,
    private val smsSendGateway: Provider<SmsSendGateway>,
    private val historyImportGateway: Provider<HistoryImportGateway>,
    private val markReadUseCase: MarkReadUseCase,
    private val smsRoleController: SmsRoleController,
    private val spamReclassifyGateway: Provider<SpamReclassifyGateway>,
    private val notificationPrefsRepository: NotificationPrefsRepository,
    private val notificationPolicyEngine: NotificationPolicyEngine,
    private val mmsFeatureFlags: MmsFeatureFlags,
    private val mmsPendingRepository: MmsPendingRepository,
    private val mmsDownloadGateway: Provider<MmsDownloadGateway>,
    private val downloadMmsUseCase: DownloadMmsUseCase,
    private val sendMmsUseCase: SendMmsUseCase,
    private val contactRepository: ContactRepository,
) : ViewModel() {

    private val _contactSuggestions = MutableStateFlow<List<ContactSuggestion>>(emptyList())
    val contactSuggestions: StateFlow<List<ContactSuggestion>> = _contactSuggestions.asStateFlow()
    private var contactSearchJob: Job? = null

    val spamRules: StateFlow<List<SpamRule>> = spamRuleRepository.observeRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val importProgress: StateFlow<ImportProgress> = ImportProgressStore.progress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ImportProgress())

    val notificationConfigs: StateFlow<Map<Folder, FolderNotificationConfig>> =
        notificationPrefsRepository.observeConfigs()
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                NotificationPolicyEngine.defaultConfigs(),
            )

    val mmsEnabled: StateFlow<Boolean> = mmsFeatureFlags.observeMmsEnabled()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Incomplete queue only — fully ingested rows are deleted / filtered out. */
    val mmsPending: StateFlow<List<MmsPending>> = mmsPendingRepository.observeIncomplete()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val mmsPendingCount: StateFlow<Int> = mmsPendingRepository.observePendingCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /** Unread inbound message totals per folder (for tab badges / archive menu). */
    val folderUnreadCounts: StateFlow<Map<Folder, Int>> = combine(
        messageRepository.observeThreads(Folder.INBOX),
        messageRepository.observeThreads(Folder.CONTACTS),
        messageRepository.observeThreads(Folder.SPAM),
        messageRepository.observeThreads(Folder.ARCHIVE),
    ) { inbox, contacts, spam, archive ->
        mapOf(
            Folder.INBOX to inbox.sumOf { it.unreadCount },
            Folder.CONTACTS to contacts.sumOf { it.unreadCount },
            Folder.SPAM to spam.sumOf { it.unreadCount },
            Folder.ARCHIVE to archive.sumOf { it.unreadCount },
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        mapOf(
            Folder.INBOX to 0,
            Folder.CONTACTS to 0,
            Folder.SPAM to 0,
            Folder.ARCHIVE to 0,
        ),
    )

    private val _showImportDialog = MutableStateFlow(false)
    val showImportDialog: StateFlow<Boolean> = _showImportDialog.asStateFlow()

    private val _selectedImportLimit = MutableStateFlow<Int?>(ImportDefaults.DEFAULT_MESSAGE_LIMIT)
    val selectedImportLimit: StateFlow<Int?> = _selectedImportLimit.asStateFlow()

    private val _spamTestResult = MutableStateFlow<String?>(null)
    val spamTestResult: StateFlow<String?> = _spamTestResult.asStateFlow()

    private val _showClearSpamDialog = MutableStateFlow(false)
    val showClearSpamDialog: StateFlow<Boolean> = _showClearSpamDialog.asStateFlow()

    /**
     * False until the first Room emission for the default folder query completes.
     * UI shows a splash instead of a false empty state during the cold-start gap.
     */
    private val _threadsReady = MutableStateFlow(false)
    val threadsReady: StateFlow<Boolean> = _threadsReady.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching {
                // Default tab is Contacts — wait for first DB emission (list may be empty).
                messageRepository.observeThreads(Folder.CONTACTS).first()
            }
            _threadsReady.value = true
        }
        viewModelScope.launch {
            val done = historyImportGateway.get().isImportPromptDone()
            if (!done) {
                _showImportDialog.value = true
            }
        }
    }

    fun openImportDialog() {
        _selectedImportLimit.value = ImportDefaults.DEFAULT_MESSAGE_LIMIT
        _showImportDialog.value = true
    }

    fun dismissImportDialog() {
        _showImportDialog.value = false
    }

    fun selectImportLimit(limit: Int?) {
        _selectedImportLimit.value = limit
    }

    fun confirmImport() {
        val limit = _selectedImportLimit.value
        _showImportDialog.value = false
        viewModelScope.launch {
            historyImportGateway.get().markImportPromptDone()
            historyImportGateway.get().startImport(limit)
        }
    }

    fun skipImport() {
        _showImportDialog.value = false
        viewModelScope.launch {
            historyImportGateway.get().markImportPromptDone()
        }
    }

    fun threads(folder: Folder): Flow<List<ThreadSummary>> =
        messageRepository.observeThreads(folder)

    fun messages(threadId: Long): Flow<List<Message>> =
        messageRepository.observeMessages(threadId)

    /** Participants (members) of a thread, refreshed when messages change. */
    fun threadParticipants(threadId: Long): Flow<List<Participant>> = flow {
        emit(messageRepository.getParticipants(threadId))
        // Re-emit whenever the underlying data might have changed (e.g., contact refresh).
        messageRepository.observeMessages(threadId).collect { _ ->
            emit(messageRepository.getParticipants(threadId))
        }
    }

    fun attachments(threadId: Long): Flow<List<Attachment>> =
        messageRepository.observeAttachmentsForThread(threadId)

    fun thread(threadId: Long): Flow<ThreadSummary?> = flow {
        emit(messageRepository.getThread(threadId))
        messageRepository.observeMessages(threadId).collect {
            emit(messageRepository.getThread(threadId))
        }
    }

    fun openThread(threadId: Long) {
        viewModelScope.launch {
            markReadUseCase.markThreadRead(threadId)
        }
    }

    fun markThreadRead(threadId: Long) {
        viewModelScope.launch {
            markReadUseCase.markThreadRead(threadId)
        }
    }

    fun markThreadUnread(threadId: Long) {
        viewModelScope.launch {
            markReadUseCase.markThreadUnread(threadId)
        }
    }

    fun segmentCount(body: String): Int =
        if (body.isEmpty()) 1 else smsSendGateway.get().segmentCount(body)

    private val _sendFeedback = MutableStateFlow<String?>(null)
    val sendFeedback: StateFlow<String?> = _sendFeedback.asStateFlow()

    /**
     * Normalized unique recipients for UI hints (group count). Invalid tokens are dropped.
     */
    fun parseRecipients(raw: String): List<String> =
        PhoneNormalize.parseRecipientsForSend(raw).valid

    /**
     * Debounced address-book search for the incomplete last recipient token.
     * Call from compose "To" [onValueChange].
     */
    fun onComposeAddressQuery(raw: String) {
        val token = RecipientField.lastToken(raw)
        contactSearchJob?.cancel()
        if (token.length < 1) {
            _contactSuggestions.value = emptyList()
            return
        }
        contactSearchJob = viewModelScope.launch {
            delay(180)
            _contactSuggestions.value = runCatching {
                contactRepository.search(token, limit = 12)
            }.getOrDefault(emptyList())
        }
    }

    fun clearContactSuggestions() {
        contactSearchJob?.cancel()
        _contactSuggestions.value = emptyList()
    }

    /** Apply a contact pick into the multi-recipient field; returns the new "To" text. */
    fun applyContactSuggestion(raw: String, suggestion: ContactSuggestion): String {
        clearContactSuggestions()
        val number = PhoneNormalize.normalizeOutbound(suggestion.number) ?: suggestion.number.trim()
        return RecipientField.replaceLastToken(raw, number)
    }

    fun sendSms(
        address: String,
        body: String,
        attachmentPaths: List<Pair<String, String>> = emptyList(), // path to contentType
        onDone: (Long?) -> Unit = {},
    ) {
        viewModelScope.launch {
            val validation = PhoneNormalize.parseRecipientsForSend(address)
            validation.errorMessage()?.let { err ->
                _sendFeedback.value = err
                onDone(null)
                return@launch
            }
            val recipients = validation.valid
            val parts = attachmentPaths.mapIndexed { i, (path, mime) ->
                val file = java.io.File(path)
                AttachmentDraft(
                    partIndex = i,
                    contentType = mime.ifBlank { "application/octet-stream" },
                    fileName = file.name.ifBlank { "part$i" },
                    localPath = path,
                    sizeBytes = file.length(),
                )
            }
            val useMms = MmsSizeLimits.requiresMms(recipients, parts)
            if (!useMms) {
                val primary = recipients.first()
                val ts = System.currentTimeMillis()
                val key = Idempotency.smsKey(
                    subscriptionId = -1,
                    originatingAddress = primary,
                    serviceCenter = null,
                    timestampMillis = ts,
                    body = body,
                    pduBlobSha256OrEmpty = "",
                    format = "out",
                )
                val draft = OutboundMessageDraft(
                    idempotencyKey = key,
                    address = primary,
                    body = body,
                    timestamp = ts,
                    subscriptionId = -1,
                    status = MessageStatus.SENDING,
                )
                val msg = messageRepository.upsertOutbound(draft)
                smsSendGateway.get().insertSentProvider(primary, body, ts, -1)
                smsSendGateway.get().sendText(primary, body, -1, msg.id)
                // Additional recipients as separate SMS (simple multi-SMS)
                recipients.drop(1).forEach { r ->
                    val k = Idempotency.smsKey(-1, r, null, ts, body, "", "out")
                    val d = OutboundMessageDraft(k, r, body, ts, -1, status = MessageStatus.SENDING)
                    val m = messageRepository.upsertOutbound(d)
                    smsSendGateway.get().insertSentProvider(r, body, ts, -1)
                    smsSendGateway.get().sendText(r, body, -1, m.id)
                }
                _sendFeedback.value = null
                onDone(msg.threadId)
                return@launch
            }

            val size = MmsSizeLimits.check(parts, body.toByteArray().size)
            if (!size.ok) {
                _sendFeedback.value = "Attachment too large (max 1 MB total)"
                onDone(null)
                return@launch
            }
            _sendFeedback.value = "Sending MMS…"
            val outcome = sendMmsUseCase.send(
                recipients = recipients,
                body = body,
                parts = parts,
                force = true,
            )
            _sendFeedback.value = formatSendResult(outcome.result)
            onDone(outcome.message?.threadId)
        }
    }

    private fun formatSendResult(r: MmsSendResult): String = when (r) {
        is MmsSendResult.Ok -> "MMS accepted by carrier"
        is MmsSendResult.WaitingForMobileData -> "Need mobile data: ${r.detail}"
        is MmsSendResult.Failed -> when {
            r.detail.startsWith("mmsc_rejected") ->
                "Carrier rejected MMS (${r.detail.removePrefix("mmsc_rejected:")})"
            r.detail.startsWith("invalid_recipients:") ->
                "Invalid recipient(s): ${r.detail.removePrefix("invalid_recipients:")}"
            r.detail == "no_recipients" -> "Add at least one recipient"
            else -> "MMS failed: ${r.detail}"
        }
    }

    /** Reply in an existing thread using its primary address key. */
    fun replyInThread(
        threadId: Long,
        body: String,
        attachmentPaths: List<Pair<String, String>> = emptyList(),
        onDone: (Boolean) -> Unit = {},
    ) {
        viewModelScope.launch {
            val thread = messageRepository.getThread(threadId)
            val trimmed = body.trim()
            if (thread == null || (trimmed.isEmpty() && attachmentPaths.isEmpty())) {
                onDone(false)
                return@launch
            }
            val rawRecipients = thread.normalizedAddressKey
                .split('\u001F')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty {
                    listOfNotNull(
                        thread.normalizedAddressKey.substringBefore('\u001F')
                            .ifBlank { thread.displayName }
                            .takeIf { it.isNotBlank() },
                    )
                }
            val validation = PhoneNormalize.validateRecipients(rawRecipients)
            if (validation.valid.isEmpty()) {
                _sendFeedback.value = validation.errorMessage() ?: "Invalid recipient"
                onDone(false)
                return@launch
            }
            val recipients = validation.valid
            val parts = attachmentPaths.mapIndexed { i, (path, mime) ->
                val file = java.io.File(path)
                AttachmentDraft(
                    partIndex = i,
                    contentType = mime.ifBlank { "application/octet-stream" },
                    fileName = file.name.ifBlank { "part$i" },
                    localPath = path,
                    sizeBytes = file.length(),
                )
            }
            if (MmsSizeLimits.requiresMms(recipients, parts)) {
                val size = MmsSizeLimits.check(parts, trimmed.toByteArray().size)
                if (!size.ok) {
                    _sendFeedback.value = "Attachment too large (max 1 MB total)"
                    onDone(false)
                    return@launch
                }
                _sendFeedback.value = "Sending MMS…"
                val outcome = sendMmsUseCase.send(
                    recipients = recipients,
                    body = trimmed,
                    parts = parts,
                    force = true,
                )
                _sendFeedback.value = formatSendResult(outcome.result)
                onDone(outcome.result is MmsSendResult.Ok)
                return@launch
            }
            val address = recipients.first()
            val ts = System.currentTimeMillis()
            val key = Idempotency.smsKey(
                subscriptionId = -1,
                originatingAddress = address,
                serviceCenter = null,
                timestampMillis = ts,
                body = trimmed,
                pduBlobSha256OrEmpty = "",
                format = "out",
            )
            val draft = OutboundMessageDraft(
                idempotencyKey = key,
                address = address,
                body = trimmed,
                timestamp = ts,
                subscriptionId = -1,
                status = MessageStatus.SENDING,
                providerThreadId = thread.providerThreadId,
            )
            val msg = messageRepository.upsertOutbound(draft)
            smsSendGateway.get().insertSentProvider(address, trimmed, ts, -1)
            smsSendGateway.get().sendText(address, trimmed, -1, msg.id)
            onDone(true)
        }
    }

    /** Send a reaction emoji on a specific message as an outbound SMS. */
    fun sendReaction(
        threadId: Long,
        targetMessageId: Long,
        emoji: String,
    ) {
        viewModelScope.launch {
            val msg = messageRepository.reactToMessage(targetMessageId, emoji)
                ?: run {
                    _sendFeedback.value = "Could not react to this message"
                    return@launch
                }
            // msg.senderAddress is the original sender's address — our reply target
            val address = msg.senderAddress
            smsSendGateway.get().insertSentProvider(address, msg.body, msg.timestamp, -1)
            val result = smsSendGateway.get().sendText(address, msg.body, -1, msg.id)
            if (result.isSuccess) {
                messageRepository.updateMessageStatus(msg.id, MessageStatus.SENT)
            } else {
                messageRepository.updateMessageStatus(msg.id, MessageStatus.FAILED)
            }
        }
    }

    fun notSpam(threadId: Long) {
        viewModelScope.launch {
            val t = messageRepository.getThread(threadId) ?: return@launch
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

    fun archiveThread(threadId: Long) {
        viewModelScope.launch {
            messageRepository.setFolderOverride(threadId, Folder.ARCHIVE)
        }
    }

    /** Clear archive sticky override and recompute Spam/Contacts/Inbox. */
    fun unarchiveThread(threadId: Long) {
        viewModelScope.launch {
            messageRepository.setFolderOverride(threadId, null)
        }
    }

    /** Rename a group chat (blank clears custom title). */
    fun renameThread(threadId: Long, title: String?) {
        viewModelScope.launch {
            messageRepository.setThreadCustomTitle(threadId, title)
        }
    }

    /** Snooze notifications for [threadId] until [System.currentTimeMillis()] + [durationMs]. */
    fun snoozeConversation(threadId: Long, durationMs: Long) {
        viewModelScope.launch {
            val until = System.currentTimeMillis() + durationMs
            messageRepository.setSnooze(threadId, until)
        }
    }

    /** Clear an active snooze on [threadId]. */
    fun clearSnooze(threadId: Long) {
        viewModelScope.launch {
            messageRepository.setSnooze(threadId, null)
        }
    }

    fun showClearSpamDialog() {
        _showClearSpamDialog.value = true
    }

    fun dismissClearSpamDialog() {
        _showClearSpamDialog.value = false
    }

    fun clearAllSpam() {
        _showClearSpamDialog.value = false
        viewModelScope.launch {
            messageRepository.deleteAllThreads(Folder.SPAM)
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
                    spamReclassifyGateway.get().enqueueReclassify()
                    onError(null)
                }
                is SaveRuleResult.Error -> onError(result.message)
            }
        }
    }

    fun toggleSpamRule(rule: SpamRule) {
        viewModelScope.launch {
            spamRuleRepository.save(rule.copy(enabled = !rule.enabled))
            spamClassifier.replaceRules(spamRuleRepository.getEnabledRulesOrdered())
            spamReclassifyGateway.get().enqueueReclassify()
        }
    }

    fun deleteSpamRule(ruleId: Long) {
        viewModelScope.launch {
            spamRuleRepository.delete(ruleId)
            spamClassifier.replaceRules(spamRuleRepository.getEnabledRulesOrdered())
            spamReclassifyGateway.get().enqueueReclassify()
        }
    }

    fun testSpamRule(sender: String, body: String) {
        viewModelScope.launch {
            spamClassifier.replaceRules(spamRuleRepository.getEnabledRulesOrdered())
            val match = spamClassifier.classify(sender, body)
            _spamTestResult.value = if (match == null) {
                "No match (would go to Contacts/Inbox by folder rules)"
            } else {
                "Matched rule: ${match.ruleName} (#${match.ruleId})"
            }
        }
    }

    fun diagnosticsSnapshot(): DiagnosticsSnapshot = DiagnosticsSnapshot(
        isDefaultSms = smsRoleController.isDefaultSms(),
        importRunning = importProgress.value.isRunning,
        lastImportCount = importProgress.value.imported,
    )

    private val _reactionScanBusy = MutableStateFlow(false)
    val reactionScanBusy: StateFlow<Boolean> = _reactionScanBusy.asStateFlow()

    private val _reactionScanResult = MutableStateFlow<String?>(null)
    val reactionScanResult: StateFlow<String?> = _reactionScanResult.asStateFlow()

    /** Explicit user action: scan stored message bodies for reaction SMS. */
    fun scanReactionsFromBodies() {
        if (_reactionScanBusy.value) return
        viewModelScope.launch {
            _reactionScanBusy.value = true
            _reactionScanResult.value = null
            try {
                val n = messageRepository.backfillReactionsFromBodies()
                _reactionScanResult.value = if (n == 0) {
                    "No new reactions found"
                } else {
                    "Marked $n message(s) as reactions"
                }
            } catch (t: Throwable) {
                _reactionScanResult.value = "Scan failed: ${t.message ?: "error"}"
            } finally {
                _reactionScanBusy.value = false
            }
        }
    }

    fun updateNotificationConfig(config: FolderNotificationConfig) {
        viewModelScope.launch {
            notificationPrefsRepository.saveFolder(config)
            notificationPolicyEngine.updateFolder(config)
        }
    }

    fun setMmsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            mmsFeatureFlags.setMmsEnabled(enabled)
            if (enabled) {
                promoteDisabledMmsAndScheduleDownloads()
            }
        }
    }

    private val _mmsDownloadInFlight = MutableStateFlow<Set<Long>>(emptySet())
    val mmsDownloadInFlight: StateFlow<Set<Long>> = _mmsDownloadInFlight.asStateFlow()

    private val _mmsDownloadFeedback = MutableStateFlow<String?>(null)
    val mmsDownloadFeedback: StateFlow<String?> = _mmsDownloadFeedback.asStateFlow()

    fun clearMmsDownloadFeedback() {
        _mmsDownloadFeedback.value = null
    }

    /**
     * Manual retrieve: calls [DownloadMmsUseCase] directly (injected into the ViewModel).
     * Do not route this through [MmsDownloadGateway] with a use-case dependency — that
     * previously broke Hilt Singleton generation (Nest accessor NoSuchMethodError).
     */
    fun requestMmsDownload(pendingId: Long) {
        if (pendingId in _mmsDownloadInFlight.value) return
        viewModelScope.launch {
            _mmsDownloadInFlight.value = _mmsDownloadInFlight.value + pendingId
            _mmsDownloadFeedback.value = "Downloading #$pendingId…"
            try {
                mmsPendingRepository.updateStatus(
                    pendingId,
                    MmsPendingStatus.DOWNLOADING,
                    detail = "user_requested",
                )
                val result = downloadMmsUseCase.download(pendingId, force = true)
                _mmsDownloadFeedback.value = MmsDownloadFeedback.format(result)
            } catch (t: Throwable) {
                _mmsDownloadFeedback.value = MmsDownloadFeedback.formatError(t)
                mmsPendingRepository.updateStatus(
                    pendingId,
                    MmsPendingStatus.FAILED,
                    detail = t.message ?: "download_error",
                )
            } finally {
                _mmsDownloadInFlight.value = _mmsDownloadInFlight.value - pendingId
            }
        }
    }

    private suspend fun promoteDisabledMmsAndScheduleDownloads() {
        mmsPendingRepository.listByStatus(MmsPendingStatus.DISABLED).forEach { item ->
            mmsPendingRepository.updateStatus(item.id, MmsPendingStatus.PENDING, detail = null)
        }
        val ids = buildList {
            addAll(mmsPendingRepository.listByStatus(MmsPendingStatus.PENDING).map { it.id })
            addAll(mmsPendingRepository.listByStatus(MmsPendingStatus.WAITING_FOR_MOBILE_DATA).map { it.id })
            addAll(mmsPendingRepository.listByStatus(MmsPendingStatus.FAILED).map { it.id })
        }.distinct()
        if (ids.isNotEmpty()) {
            mmsDownloadGateway.get().enqueueDownloads(ids)
        }
    }
}
