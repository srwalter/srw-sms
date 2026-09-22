package com.srwalter.sms.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import com.srwalter.sms.common.ImportDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import android.widget.Toast
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.core.content.FileProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.srwalter.sms.domain.SmilPresentation
import com.srwalter.sms.domain.SmilPresentationBuilder
import com.srwalter.sms.domain.SmilResolvedElement
import com.srwalter.sms.model.Attachment
import com.srwalter.sms.model.Direction
import com.srwalter.sms.model.Folder
import com.srwalter.sms.model.Message
import com.srwalter.sms.model.MessageType
import com.srwalter.sms.model.Participant
import com.srwalter.sms.model.ThreadSummary
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable
fun SrwSmsAppNav(
    initialAddress: String? = null,
    initialThreadId: Long? = null,
    onRequestDefaultSms: () -> Unit = {},
    onRequestPermissions: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: MessagingViewModel = hiltViewModel(),
) {
    val threadsReady by viewModel.threadsReady.collectAsState()
    if (!threadsReady) {
        AppLoadingSplash(modifier = modifier)
        return
    }

    val nav = rememberNavController()
    LaunchedEffect(initialThreadId) {
        val id = initialThreadId
        if (id != null && id > 0) {
            nav.navigate("thread/$id")
        }
    }
    val start = if (initialAddress.isNullOrBlank()) "folders" else "compose?address={initialAddress}"
    NavHost(navController = nav, startDestination = "folders", modifier = modifier) {
        composable("folders") {
            FolderShell(
                viewModel = viewModel,
                onOpenThread = { id -> nav.navigate("thread/$id") },
                onCompose = { nav.navigate("compose") },
onSpamSettings = { nav.navigate("spam_rules") },
                onDiagnostics = { nav.navigate("diagnostics") },
                onNotificationSettings = { nav.navigate("notification_settings") },
                onMms = { nav.navigate("mms") },
            )
        }
        composable(
            "thread/{threadId}",
            arguments = listOf(navArgument("threadId") { type = NavType.LongType }),
        ) { entry ->
            val id = entry.arguments?.getLong("threadId") ?: return@composable
            ThreadDetailScreen(
                threadId = id,
                viewModel = viewModel,
                onBack = { nav.popBackStack() },
            )
        }
        composable("compose") {
            ComposeScreen(
                initialAddress = initialAddress.orEmpty(),
                viewModel = viewModel,
                onSent = { threadId ->
                    if (threadId != null) nav.navigate("thread/$threadId") {
                        popUpTo("folders")
                    } else nav.popBackStack()
                },
                onBack = { nav.popBackStack() },
            )
        }
        composable("spam_rules") {
            SpamRulesScreen(viewModel = viewModel, onBack = { nav.popBackStack() })
        }
composable("diagnostics") {
            val reactionScanResult by viewModel.reactionScanResult.collectAsState()
            val reactionScanBusy by viewModel.reactionScanBusy.collectAsState()
            DiagnosticsScreen(
                snapshot = viewModel.diagnosticsSnapshot(),
                onRequestDefaultSms = onRequestDefaultSms,
                onRequestPermissions = onRequestPermissions,
                onBack = { nav.popBackStack() },
                onScanReactions = viewModel::scanReactionsFromBodies,
                reactionScanResult = reactionScanResult,
                reactionScanBusy = reactionScanBusy,
            )
        }
composable("notification_settings") {
            NotificationSettingsScreen(
                viewModel = viewModel,
                onBack = { nav.popBackStack() },
            )
        }
        composable("mms") {
            MmsPendingScreen(
                viewModel = viewModel,
                onBack = { nav.popBackStack() },
            )
        }
    }
}

@Composable
fun AppLoadingSplash(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("app_loading_splash"),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "srw-sms",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(top = 28.dp)
                    .size(40.dp)
                    .testTag("app_loading_progress"),
            )
            Text(
                text = "Loading conversations…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp),
            )
            LinearProgressIndicator(
                modifier = Modifier
                    .padding(top = 24.dp)
                    .width(200.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderShell(
    viewModel: MessagingViewModel,
    onOpenThread: (Long) -> Unit,
    onCompose: () -> Unit,
    onSpamSettings: () -> Unit,
    onDiagnostics: () -> Unit = {},
    onNotificationSettings: () -> Unit = {},
    onMms: () -> Unit = {},
) {
    var folder by remember { mutableStateOf(Folder.CONTACTS) }
    var menuExpanded by remember { mutableStateOf(false) }
    var unreadOnly by remember { mutableStateOf(false) }
    var threadMenu by remember { mutableStateOf<ThreadSummary?>(null) }
    val threads by viewModel.threads(folder).collectAsState(initial = emptyList())
    val visibleThreads = remember(threads, unreadOnly) {
        if (unreadOnly) threads.filter { it.unreadCount > 0 } else threads
    }
    val folderUnread by viewModel.folderUnreadCounts.collectAsState()
    val importProgress by viewModel.importProgress.collectAsState()
    val mmsEnabled by viewModel.mmsEnabled.collectAsState()
    val showImportDialog by viewModel.showImportDialog.collectAsState()
    val selectedLimit by viewModel.selectedImportLimit.collectAsState()
    val showClearSpamDialog by viewModel.showClearSpamDialog.collectAsState()
    if (showImportDialog) {
        ImportHistoryDialog(
            selectedLimit = selectedLimit,
            onSelect = viewModel::selectImportLimit,
            onConfirm = viewModel::confirmImport,
            onSkip = viewModel::skipImport,
        )
    }
    if (showClearSpamDialog) {
        AlertDialog(
            onDismissRequest = viewModel::dismissClearSpamDialog,
            title = { Text("Delete all spam") },
            text = { Text("This will permanently delete all conversations in the Spam folder.") },
            confirmButton = {
                TextButton(
                    onClick = viewModel::clearAllSpam,
                    modifier = Modifier.testTag("clear_spam_confirm"),
                ) { Text("Delete all") }
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissClearSpamDialog,
                    modifier = Modifier.testTag("clear_spam_cancel"),
                ) { Text("Cancel") }
            },
        )
    }
    threadMenu?.let { target ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { threadMenu = null },
            title = {
                Text(target.displayName.ifBlank { target.normalizedAddressKey })
            },
            text = {
                Column {
                    if (target.unreadCount > 0) {
                        Text("${target.unreadCount} unread message(s)")
                    } else {
                        Text("No unread messages")
                    }
                    TextButton(
                        onClick = {
                            viewModel.markThreadUnread(target.id)
                            threadMenu = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("mark_unread"),
                    ) { Text("Mark as unread") }
                    if (target.unreadCount > 0) {
                        TextButton(
                            onClick = {
                                viewModel.markThreadRead(target.id)
                                threadMenu = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("mark_read"),
                        ) { Text("Mark as read") }
                    }
                    if (target.folder == Folder.ARCHIVE || target.folderOverride == Folder.ARCHIVE) {
                        TextButton(
                            onClick = {
                                viewModel.unarchiveThread(target.id)
                                threadMenu = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("unarchive_thread"),
                        ) { Text("Unarchive") }
                    } else {
                        TextButton(
                            onClick = {
                                viewModel.archiveThread(target.id)
                                threadMenu = null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("archive_thread"),
                        ) { Text("Archive") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { threadMenu = null }) { Text("Cancel") }
            },
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val title = when (folder) {
                        Folder.ARCHIVE -> "Archive"
                        Folder.SPAM -> "Spam"
                        else -> "srw-sms"
                    }
                    Text(title, modifier = Modifier.testTag("folder_title"))
                },
                navigationIcon = {
                    if (folder == Folder.ARCHIVE) {
                        FilledTonalIconButton(
                            onClick = { folder = Folder.INBOX },
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .testTag("archive_back"),
                        ) {
                            Text(
                                text = "\u2190",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                },
                actions = {
                    if (folder == Folder.SPAM && threads.isNotEmpty()) {
                        TextButton(
                            onClick = viewModel::showClearSpamDialog,
                            modifier = Modifier.testTag("clear_spam"),
                        ) { Text("Delete all") }
                    }
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.testTag("overflow_menu"),
                    ) {
                        Text(
                            text = "\u2630", // hamburger
                            style = MaterialTheme.typography.headlineSmall,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = {
                                val n = folderUnread[Folder.ARCHIVE] ?: 0
                                Text(if (n > 0) "Archive ($n unread)" else "Archive")
                            },
                            onClick = {
                                menuExpanded = false
                                folder = Folder.ARCHIVE
                            },
                            modifier = Modifier.testTag("menu_archive"),
                        )
                        DropdownMenuItem(
                            text = { Text("Notifications") },
                            onClick = {
                                menuExpanded = false
                                onNotificationSettings()
                            },
                            modifier = Modifier.testTag("menu_notifications"),
                        )
                        DropdownMenuItem(
                            text = { Text("Spam rules") },
                            onClick = {
                                menuExpanded = false
                                onSpamSettings()
                            },
                            modifier = Modifier.testTag("menu_spam_rules"),
                        )
                        DropdownMenuItem(
                            text = { Text("MMS") },
                            onClick = {
                                menuExpanded = false
                                onMms()
                            },
                            modifier = Modifier.testTag("menu_mms"),
                        )
                        DropdownMenuItem(
                            text = { Text("Diagnostics") },
                            onClick = {
                                menuExpanded = false
                                onDiagnostics()
                            },
                            modifier = Modifier.testTag("menu_diagnostics"),
                        )
                        DropdownMenuItem(
                            text = { Text("Import history") },
                            onClick = {
                                menuExpanded = false
                                viewModel.openImportDialog()
                            },
                            modifier = Modifier.testTag("import_history"),
                        )
                    }
                },
            )
        },
    bottomBar = {
            if (folder != Folder.ARCHIVE) {
                NavigationBar(
                    modifier = Modifier.navigationBarsPadding(),
                ) {
                    listOf(Folder.INBOX, Folder.CONTACTS, Folder.SPAM).forEach { f ->
                        val unread = folderUnread[f] ?: 0
                        NavigationBarItem(
                            selected = folder == f,
                            onClick = { folder = f },
                            icon = {
                                BadgedBox(
                                    badge = {
                                        if (unread > 0) {
                                            Badge(
                                                modifier = Modifier.testTag("tab_badge_${f.name.lowercase()}"),
                                            ) {
                                                Text(if (unread > 99) "99+" else "$unread")
                                            }
                                        }
                                    },
                                ) {
                                    Text(f.name.take(1))
                                }
                            },
                            label = {
                                Text(f.name.lowercase().replaceFirstChar { it.uppercase() })
                            },
                            modifier = Modifier.testTag("tab_${f.name.lowercase()}"),
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (folder != Folder.ARCHIVE) {
                FloatingActionButton(
                    onClick = onCompose,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .testTag("fab_compose"),
                ) {
                    Text("+")
                }
            }
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (importProgress.isRunning) {
                ImportProgressBanner(progress = importProgress)
            }
            if (!mmsEnabled) {
                MmsDisabledBanner(onFix = onMms)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = unreadOnly,
                    onClick = { unreadOnly = !unreadOnly },
                    label = { Text("Unread only") },
                    modifier = Modifier.testTag("filter_unread_only"),
                )
            }
            if (visibleThreads.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (unreadOnly) {
                            "No unread conversations in ${folder.name.lowercase()}"
                        } else {
                            "No conversations in ${folder.name.lowercase()}"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("empty_folder"),
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f).testTag("thread_list")) {
                    items(visibleThreads, key = { it.id }) { t ->
                        ThreadRow(
                            thread = t,
                            onClick = { onOpenThread(t.id) },
                            onLongClick = { threadMenu = t },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ThreadRow(
    thread: ThreadSummary,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
) {
    val unread = thread.unreadCount > 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(16.dp)
            .testTag("thread_${thread.id}"),
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            val label = thread.displayName.ifBlank { thread.normalizedAddressKey }
            Text(
                text = label.take(1).uppercase(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.padding(end = 12.dp).testTag("thread_avatar"),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (unread) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (unread) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .testTag("unread_badge"),
                ) {
                    Text(
                        text = if (thread.unreadCount > 99) "99+" else "${thread.unreadCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
        Text(
            text = thread.snippet,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (unread) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThreadDetailScreen(
    threadId: Long,
    viewModel: MessagingViewModel,
    onBack: () -> Unit,
) {
    LaunchedEffect(threadId) { viewModel.openThread(threadId) }
    val messages by viewModel.messages(threadId).collectAsState(initial = emptyList())
    val attachments by viewModel.attachments(threadId).collectAsState(initial = emptyList())
    val attachmentsByMessage = remember(attachments) { attachments.groupBy { it.messageId } }
    val thread by viewModel.thread(threadId).collectAsState(initial = null)
    val context = LocalContext.current
    var replyText by remember(threadId) { mutableStateOf("") }
    var sending by remember(threadId) { mutableStateOf(false) }
    var showRename by remember(threadId) { mutableStateOf(false) }
    var renameDraft by remember(threadId) { mutableStateOf("") }
    var menuExpanded by remember(threadId) { mutableStateOf(false) }
    var showMembersDialog by remember(threadId) { mutableStateOf(false) }
    var showSnoozeDialog by remember(threadId) { mutableStateOf(false) }
    val participants by viewModel.threadParticipants(threadId).collectAsState(initial = emptyList())
    var expandedReactionMessageId by remember(threadId) { mutableStateOf<Long?>(null) }
    val pendingAttachments = remember(threadId) { mutableStateListOf<Pair<String, String>>() }
    val segments = viewModel.segmentCount(replyText)
    val sendFeedback by viewModel.sendFeedback.collectAsState()
    val attachLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        copyUriToCache(context, uri)?.let { pendingAttachments.add(it) }
    }
    if (showRename) {
        AlertDialog(
            onDismissRequest = { showRename = false },
            title = { Text("Rename group") },
            text = {
                TextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text("Group name") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_group_field"),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameThread(threadId, renameDraft)
                        showRename = false
                    },
                    modifier = Modifier.testTag("rename_group_save"),
                ) { Text("Save") }
            },
            dismissButton = {
                Row {
                    if (thread?.hasCustomTitle == true) {
                        TextButton(
                            onClick = {
                                viewModel.renameThread(threadId, null)
                                showRename = false
                            },
                            modifier = Modifier.testTag("rename_group_reset"),
                        ) { Text("Reset") }
                    }
                    TextButton(onClick = { showRename = false }) { Text("Cancel") }
                }
            },
        )
    }
    if (showMembersDialog) {
        AlertDialog(
            onDismissRequest = { showMembersDialog = false },
            title = { Text("Group members (${participants.size})") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    items(participants, key = { it.address }) { p ->
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Text(
                                text = p.displayName?.takeIf { it.isNotBlank() } ?: p.address,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = p.address,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMembersDialog = false }) { Text("Close") }
            },
            modifier = Modifier.testTag("members_dialog"),
        )
    }
    if (showSnoozeDialog) {
        AlertDialog(
            onDismissRequest = { showSnoozeDialog = false },
            title = { Text("Snooze notifications") },
            text = {
                Column {
                    val isAlreadySnoozed = thread?.snoozedUntilEpochMillis != null
                        && System.currentTimeMillis() < thread!!.snoozedUntilEpochMillis!!
                    if (isAlreadySnoozed) {
                        TextButton(
                            onClick = {
                                viewModel.clearSnooze(threadId)
                                showSnoozeDialog = false
                            },
                            modifier = Modifier.fillMaxWidth().testTag("unsnooze_thread"),
                        ) { Text("Turn off snooze") }
                    }
                    com.srwalter.sms.domain.NotificationPolicyEngine.SNOOZE_PRESETS.forEach { (label, ms) ->
                        TextButton(
                            onClick = {
                                viewModel.snoozeConversation(threadId, ms)
                                showSnoozeDialog = false
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("snooze_${label.replace(" ", "_")}"),
                        ) { Text(label) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSnoozeDialog = false }) { Text("Cancel") }
            },
            modifier = Modifier.testTag("snooze_dialog"),
        )
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val title = thread?.displayName?.ifBlank { thread?.normalizedAddressKey } ?: "Thread"
                    Text(
                        text = if (thread?.isGroup == true) "Group · $title" else title,
                        modifier = if (thread?.isGroup == true) {
                            Modifier
                                .clickable {
                                    renameDraft = thread?.displayName.orEmpty()
                                    showRename = true
                                }
                                .testTag("thread_title_rename")
                        } else {
                            Modifier
                        },
                    )
                },
                navigationIcon = {
                    FilledTonalIconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .padding(start = 4.dp)
                            .testTag("thread_back"),
                    ) {
                        Text(
                            text = "\u2190", // ←
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.testTag("thread_menu"),
                    ) {
                        Text(
                            text = "\u2630", // hamburger
                            style = MaterialTheme.typography.headlineSmall,
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        if (thread?.isGroup == true) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                onClick = {
                                    menuExpanded = false
                                    renameDraft = thread?.displayName.orEmpty()
                                    showRename = true
                                },
                                modifier = Modifier.testTag("thread_rename"),
                            )
                            DropdownMenuItem(
                                text = { Text("View members") },
                                onClick = {
                                    menuExpanded = false
                                    showMembersDialog = true
                                },
                                modifier = Modifier.testTag("thread_view_members"),
                            )
                        }
                        if (thread?.folder == Folder.ARCHIVE || thread?.folderOverride == Folder.ARCHIVE) {
                            DropdownMenuItem(
                                text = { Text("Unarchive") },
                                onClick = {
                                    menuExpanded = false
                                    viewModel.unarchiveThread(threadId)
                                },
                                modifier = Modifier.testTag("thread_unarchive"),
                            )
                        } else {
                            DropdownMenuItem(
                                text = { Text("Archive") },
                                onClick = {
                                    menuExpanded = false
                                    viewModel.archiveThread(threadId)
                                },
                                modifier = Modifier.testTag("thread_archive"),
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Not spam") },
                            onClick = {
                                menuExpanded = false
                                viewModel.notSpam(threadId)
                            },
                            modifier = Modifier.testTag("thread_not_spam"),
                        )
                        DropdownMenuItem(
                            text = { Text("Spam") },
                            onClick = {
                                menuExpanded = false
                                viewModel.moveTo(threadId, Folder.SPAM)
                            },
                            modifier = Modifier.testTag("thread_spam"),
                        )
                        val isCurrentlySnoozed = thread?.snoozedUntilEpochMillis != null
                            && System.currentTimeMillis() < thread!!.snoozedUntilEpochMillis!!
                        DropdownMenuItem(
                            text = { Text(if (isCurrentlySnoozed) "Turn off snooze" else "Snooze…") },
                            onClick = {
                                menuExpanded = false
                                if (isCurrentlySnoozed) {
                                    viewModel.clearSnooze(threadId)
                                } else {
                                    showSnoozeDialog = true
                                }
                            },
                            modifier = Modifier.testTag("thread_snooze"),
                        )
                    }
                },
            )
        },
        bottomBar = {
            ReplyBar(
                text = replyText,
                onTextChange = { replyText = it },
                segments = segments,
                sending = sending,
                attachmentCount = pendingAttachments.size,
                onAttach = { attachLauncher.launch("image/*") },
                enabled = thread != null &&
                    (replyText.isNotBlank() || pendingAttachments.isNotEmpty()) &&
                    !sending,
                feedback = sendFeedback,
                onSend = {
                    sending = true
                    val atts = pendingAttachments.toList()
                    viewModel.replyInThread(threadId, replyText, atts) { ok ->
                        if (ok) {
                            replyText = ""
                            pendingAttachments.clear()
                        }
                        sending = false
                    }
                },
                // Edge-to-edge: one bottom inset = max(IME, nav bar), not both stacked
                // (stacking navigationBarsPadding + imePadding doubles the lift).
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.ime.union(WindowInsets.navigationBars)
                        .only(WindowInsetsSides.Bottom),
                ),
            )
        },
        // Don't let Scaffold also consume IME/nav for content (would fight bottomBar insets).
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val listState = rememberLazyListState()
        val contentMessages = remember(messages) {
            messages.filter { !it.isReaction }
        }
        val reactionsByTarget = remember(messages) {
            messages
                .filter { it.isReaction && it.reactionToMessageId != null }
                .groupBy { it.reactionToMessageId!! }
        }
        // Open (and stay) at the newest content message
        LaunchedEffect(contentMessages.size, contentMessages.lastOrNull()?.id) {
            if (contentMessages.isNotEmpty()) {
                listState.scrollToItem(contentMessages.lastIndex)
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .testTag("thread_messages"),
            reverseLayout = false,
        ) {
            items(contentMessages, key = { it.id }) { m ->
                MessageBubble(
                    message = m,
                    attachments = attachmentsByMessage[m.id].orEmpty(),
                    reactions = reactionsByTarget[m.id].orEmpty(),
                    reactionDetailOpen = expandedReactionMessageId == m.id,
                    onToggleReactionDetail = {
                        expandedReactionMessageId = if (expandedReactionMessageId == m.id) null else m.id
                    },
                    onReact = { messageId, emoji ->
                        viewModel.sendReaction(threadId, messageId, emoji)
                    },
                    isGroup = thread?.isGroup == true,
                )
            }
        }
    }
}

@Composable
fun ReplyBar(
    text: String,
    onTextChange: (String) -> Unit,
    segments: Int,
    sending: Boolean,
    enabled: Boolean,
    onSend: () -> Unit,
    attachmentCount: Int = 0,
    onAttach: () -> Unit = {},
    feedback: String? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        tonalElevation = 3.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("reply_bar"),
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            if (attachmentCount > 0) {
                Text(
                    text = "$attachmentCount attachment(s) — will send as MMS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("reply_attachment_count"),
                )
            }
            feedback?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.testTag("reply_send_feedback"),
                )
            }
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = onAttach,
                    enabled = !sending,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .testTag("reply_attach"),
                ) {
                    Text("+")
                }
                TextField(
                    value = text,
                    onValueChange = onTextChange,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("reply_text"),
                    label = { Text("Reply") },
                    minLines = 1,
                    maxLines = 5,
                    enabled = !sending,
                )
                Button(
                    onClick = onSend,
                    enabled = enabled,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .testTag("reply_send"),
                ) {
                    Text(if (sending) "…" else "Send")
                }
            }
            if (segments > 1 && attachmentCount == 0) {
                Text(
                    text = "$segments segments",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .testTag("reply_segment_count"),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageBubble(
    message: Message,
    attachments: List<Attachment> = emptyList(),
    reactions: List<Message> = emptyList(),
    reactionDetailOpen: Boolean = false,
    onToggleReactionDetail: () -> Unit = {},
    onReact: ((Long, String) -> Unit)? = null,
    /** Whether this bubble is in a group conversation (shows sender colours). */
    isGroup: Boolean = false,
) {
    val context = LocalContext.current
    val smilPresentation = remember(attachments) {
        SmilPresentationBuilder.buildFromAttachments(attachments) { att ->
            runCatching { File(att.localPath).readText(Charsets.UTF_8) }.getOrNull()
        }
    }
    // Body text already shown when SMIL text parts duplicate it — skip identical slide text.
    val bodyShown = message.body.isNotBlank()
    var showReactionPicker by remember(message.id) { mutableStateOf(false) }
    var showMessageMenu by remember(message.id) { mutableStateOf(false) }
    val isOutgoing = message.direction == Direction.OUT
    val bubbleColor = if (isOutgoing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val bubbleTextColor = if (isOutgoing) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = {},
                onLongClick = {
                    if (!message.isReaction && (onReact != null || message.body.isNotBlank())) {
                        showMessageMenu = true
                    }
                },
            )
            .padding(12.dp)
            .testTag("message_${message.id}"),
        contentAlignment = if (isOutgoing) Alignment.TopEnd else Alignment.TopStart,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(bubbleColor, RoundedCornerShape(12.dp))
                .padding(10.dp),
            horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start,
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isGroup && !isOutgoing) {
                // Group chat: coloured dot + sender name in stable participant colour
                val pColor = participantColor(message.senderAddress)
                val initial = participantInitial(message.senderAddress, message.senderDisplayName)
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(pColor),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = initial,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
                Text(
                    text = messageSenderLabel(message),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = pColor,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(start = 4.dp),
                )
            } else {
                Text(
                    text = messageSenderLabel(message),
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Text(
                text = formatMessageTimestamp(message.timestamp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .testTag("message_time_${message.id}"),
            )
        }
        if (message.type == MessageType.MMS) {
            Text(
                text = "MMS",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("message_mms_badge_${message.id}"),
            )
        }
        message.subject?.takeIf { it.isNotBlank() }?.let { sub ->
            Text(
                text = sub,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
        val displayAttachments = attachments.filterNot {
            SmilPresentationBuilder.isSmilContentType(it.contentType) ||
                it.contentType.equals("application/vnd.wap.mms-message", ignoreCase = true)
        }
        // Hide placeholder body when we have real media to show.
        val placeholderBody = message.body in setOf("(attachment)", "(image)", "(media)", "(MMS)")
        if (bodyShown && !(placeholderBody && (displayAttachments.isNotEmpty() || smilPresentation != null))) {
            Text(
                text = message.body,
                style = MaterialTheme.typography.bodyLarge,
                color = bubbleTextColor,
                textAlign = if (isOutgoing) TextAlign.End else TextAlign.Start,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("message_body_${message.id}"),
            )
        }
        if (smilPresentation != null) {
            SmilPresentationView(
                presentation = smilPresentation,
                messageBody = if (placeholderBody) "" else message.body,
                onOpenAttachment = { att -> openAttachment(context, att) },
            )
        } else {
            displayAttachments.forEach { att ->
                AttachmentRow(
                    attachment = att,
                    onOpen = { openAttachment(context, att) },
                )
            }
        }
        if (placeholderBody && displayAttachments.isEmpty() && smilPresentation == null) {
            Text(
                text = "MMS media unavailable (re-download if still on carrier)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("mms_media_unavailable"),
            )
        }
        if (reactions.isNotEmpty()) {
            val label = reactions
                .mapNotNull { it.reactionEmoji }
                .groupingBy { it }
                .eachCount()
                .entries
                .joinToString("  ") { (emoji, count) ->
                    if (count > 1) "$emoji×$count" else emoji
                }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clickable(onClick = onToggleReactionDetail)
                    .testTag("message_reactions_${message.id}"),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            // Expanded reaction detail panel — who sent what
            if (reactionDetailOpen && reactions.isNotEmpty()) {
                val grouped = reactions
                    .filterNotNull()
                    .mapNotNull { msg ->
                        msg.reactionEmoji?.let { emoji ->
                            ReactionSenderEntry(messageSenderLabel(msg), emoji, msg.timestamp)
                        }
                    }
                    .sortedByDescending { it.timestamp }
                    .groupBy { it.emoji }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    tonalElevation = 1.dp,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, start = 6.dp, end = 6.dp)
                        .testTag("message_reaction_detail_${message.id}"),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        grouped.entries.forEachIndexed { idx, (emoji, senders) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "$emoji ",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = senders.joinToString(", ") { it.displayName },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (idx < grouped.entries.size - 1) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (message.isSpam) {
            Text("spam", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
        }
        // Reaction emoji picker — opened from the message menu
        if (showReactionPicker && onReact != null) {
            ReactionEmojiPicker(
                onSelect = { emoji ->
                    onReact(message.id, emoji)
                    showReactionPicker = false
                },
                onDismiss = { showReactionPicker = false },
            )
        }
        // Message menu — long-press: selectable text (drag to select + copy) and Copy all
        if (showMessageMenu) {
            val body = message.body
            AlertDialog(
                onDismissRequest = { showMessageMenu = false },
                title = { Text("Message") },
                text = {
                    if (body.isNotBlank()) {
                        // Read-only field: long-press selects text natively (drag handles + Copy).
                        TextField(
                            value = body,
                            onValueChange = {},
                            readOnly = true,
                            textStyle = MaterialTheme.typography.bodyLarge,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent,
                                errorContainerColor = Color.Transparent,
                                cursorColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent,
                                errorIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("message_menu_text"),
                        )
                    } else {
                        Text("This message has no text to copy")
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (body.isNotBlank()) {
                                val clipboard =
                                    context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("Message", body))
                                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                            }
                            showMessageMenu = false
                        },
                        enabled = body.isNotBlank(),
                        modifier = Modifier.testTag("copy_message_text"),
                    ) { Text("Copy all") }
                },
                dismissButton = {
                    Row {
                        // Unknown inbound sender: offer to create a contact from their address
                        if (!isOutgoing && message.senderDisplayName.isNullOrBlank() && message.senderAddress.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    showMessageMenu = false
                                    val insertIntent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                                        type = ContactsContract.RawContacts.CONTENT_TYPE
                                        putExtra(ContactsContract.Intents.Insert.PHONE, message.senderAddress)
                                    }
                                    context.startActivity(insertIntent)
                                },
                                modifier = Modifier.testTag("create_contact_from_menu"),
                            ) { Text("Create contact") }
                        }
                        if (onReact != null && !message.isReaction) {
                            TextButton(
                                onClick = {
                                    showMessageMenu = false
                                    showReactionPicker = true
                                },
                                modifier = Modifier.testTag("react_from_menu"),
                            ) { Text("React…") }
                        }
                        TextButton(
                            onClick = { showMessageMenu = false },
                            modifier = Modifier.testTag("close_message_menu"),
                        ) { Text("Cancel") }
                    }
                },
                modifier = Modifier.testTag("message_menu_dialog"),
            )
        }
        }
    }
}

/** Resolve the display label for a message sender.
 * Uses contact name ([senderDisplayName]) when available; falls back to [senderAddress].
 * Outbound messages always show "You". */
private fun messageSenderLabel(msg: Message): String {
    if (msg.direction.name == "OUT") return "You"
    return msg.senderDisplayName?.takeIf { it.isNotBlank() } ?: msg.senderAddress
}

/** Entry for a single reaction sender used in the expanded detail panel. */
private data class ReactionSenderEntry(
    val displayName: String,
    val emoji: String,
    val timestamp: Long,
)

private fun formatMessageTimestamp(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(epochMs))
}

private fun openAttachment(context: android.content.Context, att: Attachment) {
    runCatching {
        val file = File(att.localPath)
        if (!file.exists()) return@runCatching
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, att.contentType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, att.fileName))
    }
}

/** Quick emoji picker row shown after long-pressing a message bubble. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReactionEmojiPicker(
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val emojis = listOf("👍", "❤️", "😂", "😮", "😢", "🚀")
    Surface(
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            .testTag("reaction_picker"),
    ) {
        Row(
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(vertical = 8.dp),
        ) {
            emojis.forEach { emoji ->
                Text(
                    text = emoji,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier
                        .clickable(onClick = { onSelect(emoji) })
                        .padding(8.dp)
                        .size(40.dp)
                        .testTag("react_emoji_$emoji"),
                )
            }
        }
    }
}

@Composable
private fun SmilPresentationView(
    presentation: SmilPresentation,
    messageBody: String,
    onOpenAttachment: (Attachment) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("smil_presentation"),
    ) {
        presentation.slides.forEachIndexed { index, slide ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (index == 0) 8.dp else 12.dp)
                    .testTag("smil_slide_$index"),
            ) {
                if (presentation.slides.size > 1) {
                    Text(
                        text = "Slide ${index + 1}" +
                            (slide.durationMs?.let { " · ${it}ms" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                slide.elements.forEach { el ->
                    when (el) {
                        is SmilResolvedElement.Image -> {
                            AttachmentRow(
                                attachment = el.attachment,
                                onOpen = { onOpenAttachment(el.attachment) },
                            )
                        }
                        is SmilResolvedElement.TextPart -> {
                            val text = remember(el.attachment.localPath) {
                                runCatching {
                                    File(el.attachment.localPath).readText(Charsets.UTF_8).trim()
                                }.getOrNull().orEmpty()
                            }
                            if (text.isNotBlank() && text != messageBody.trim()) {
                                Text(
                                    text = text,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .testTag("smil_text_${el.attachment.id}"),
                                )
                            }
                        }
                        is SmilResolvedElement.Audio,
                        is SmilResolvedElement.Video,
                        is SmilResolvedElement.Generic,
                        -> {
                            AttachmentRow(
                                attachment = el.attachment,
                                onOpen = { onOpenAttachment(el.attachment) },
                            )
                        }
                    }
                }
            }
        }
        presentation.extras.forEach { att ->
            AttachmentRow(
                attachment = att,
                onOpen = { onOpenAttachment(att) },
            )
        }
    }
}

@Composable
private fun AttachmentRow(
    attachment: Attachment,
    onOpen: () -> Unit,
) {
    if (SmilPresentationBuilder.isSmilContentType(attachment.contentType)) {
        // SMIL is layout metadata — never show as a raw download chip.
        return
    }
    val isImage = attachment.contentType.startsWith("image/")
    val isText = attachment.contentType.startsWith("text/")
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onOpen)
            .testTag("attachment_${attachment.id}"),
    ) {
        if (isImage) {
            val bitmap = remember(attachment.localPath) {
                runCatching {
                    BitmapFactory.decodeFile(attachment.localPath)
                }.getOrNull()
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = attachment.fileName,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .testTag("attachment_image_${attachment.id}"),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Text(
                    text = "Image: ${attachment.fileName}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else if (isText) {
            val text = remember(attachment.localPath) {
                runCatching {
                    File(attachment.localPath).readText(Charsets.UTF_8).trim()
                }.getOrNull()
            }
            if (!text.isNullOrBlank()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("attachment_text_${attachment.id}"),
                )
            }
        } else {
            val label = when {
                attachment.contentType.startsWith("audio/", ignoreCase = true) ->
                    "Audio: ${attachment.fileName}"
                attachment.contentType.startsWith("video/", ignoreCase = true) ->
                    "Video: ${attachment.fileName}"
                else ->
                    "${attachment.contentType} · ${attachment.fileName} (${attachment.sizeBytes} B)"
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposeScreen(
    initialAddress: String,
    viewModel: MessagingViewModel,
    onSent: (Long?) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var address by remember { mutableStateOf(initialAddress) }
    var body by remember { mutableStateOf("") }
    val pendingAttachments = remember { mutableStateListOf<Pair<String, String>>() }
    val segments = viewModel.segmentCount(body)
    val sendFeedback by viewModel.sendFeedback.collectAsState()
    val contactSuggestions by viewModel.contactSuggestions.collectAsState()
    val recipients = viewModel.parseRecipients(address)
    val willMms = recipients.size > 1 || pendingAttachments.isNotEmpty()
    val attachLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        copyUriToCache(context, uri)?.let { pendingAttachments.add(it) }
    }
    LaunchedEffect(initialAddress) {
        if (initialAddress.isNotBlank()) {
            viewModel.onComposeAddressQuery(initialAddress)
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("New message") },
                navigationIcon = { Button(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).padding(16.dp)) {
            TextField(
                value = address,
                onValueChange = {
                    address = it
                    viewModel.onComposeAddressQuery(it)
                },
                label = { Text("To (name or number; comma for group MMS)") },
                modifier = Modifier.fillMaxWidth().testTag("compose_to"),
                singleLine = true,
            )
            if (contactSuggestions.isNotEmpty()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag("compose_contact_suggestions"),
                    shape = RoundedCornerShape(8.dp),
                    tonalElevation = 2.dp,
                    shadowElevation = 2.dp,
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                    ) {
                        items(
                            items = contactSuggestions,
                            key = { "${it.contactId}_${it.number}" },
                        ) { suggestion ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        address = viewModel.applyContactSuggestion(address, suggestion)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("compose_contact_suggestion"),
                            ) {
                                Text(
                                    text = suggestion.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = buildString {
                                    append(suggestion.number)
                                    suggestion.typeLabel?.takeIf { it.isNotBlank() }?.let {
                                        append(" · ")
                                        append(it)
                                    }
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            if (recipients.size > 1) {
                Text(
                    text = "Group MMS · ${recipients.size} recipients",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 4.dp).testTag("compose_group_hint"),
                )
            }
            TextField(
                value = body,
                onValueChange = { body = it },
                label = { Text("Message") },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("compose_body"),
                minLines = 4,
            )
            if (pendingAttachments.isNotEmpty()) {
                Text(
                    text = pendingAttachments.joinToString { File(it.first).name },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp).testTag("compose_attachments"),
                )
            }
            Row(modifier = Modifier.padding(top = 8.dp)) {
                OutlinedButton(
                    onClick = { attachLauncher.launch("image/*") },
                    modifier = Modifier.testTag("compose_attach"),
                ) {
                    Text("Attach image")
                }
                if (pendingAttachments.isNotEmpty()) {
                    TextButton(
                        onClick = { pendingAttachments.clear() },
                        modifier = Modifier.testTag("compose_clear_attachments"),
                    ) {
                        Text("Clear")
                    }
                }
            }
            if (willMms) {
                Text(
                    text = "Will send as MMS (mobile data required)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(top = 4.dp).testTag("compose_mms_hint"),
                )
            } else if (segments > 1) {
                Text(
                    text = "$segments segments",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(top = 4.dp).testTag("segment_count"),
                )
            }
            sendFeedback?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 8.dp).testTag("compose_send_feedback"),
                )
            }
            Button(
                onClick = {
                    viewModel.sendSms(address, body, pendingAttachments.toList()) { threadId ->
                        onSent(threadId)
                    }
                },
                modifier = Modifier.padding(top = 16.dp).testTag("compose_send"),
                enabled = address.isNotBlank() && (body.isNotBlank() || pendingAttachments.isNotEmpty()),
            ) {
                Text(if (willMms) "Send MMS" else "Send")
            }
        }
    }
}

/** Copy a content URI into app cache for MMS part upload. Returns path to mime. */
private fun copyUriToCache(context: android.content.Context, uri: Uri): Pair<String, String>? {
    return try {
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        var name = "attach_${System.currentTimeMillis()}"
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) {
                name = c.getString(idx)?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: name
            }
        }
        val dir = File(context.cacheDir, "mms_out").apply { mkdirs() }
        val out = File(dir, name)
        context.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { input.copyTo(it) }
        } ?: return null
        out.absolutePath to mime
    } catch (_: Exception) {
        null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpamRulesScreen(viewModel: MessagingViewModel, onBack: () -> Unit) {
    val rules by viewModel.spamRules.collectAsState()
    val testResult by viewModel.spamTestResult.collectAsState()
    var name by remember { mutableStateOf("") }
    var pattern by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var testSender by remember { mutableStateOf("5551212") }
    var testBody by remember { mutableStateOf("Congratulations you won free money") }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spam rules") },
                navigationIcon = { Button(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.padding(padding).padding(16.dp)) {
            Text("RE2 patterns. BOTH matches sender OR body. Fail-open on budget.", style = MaterialTheme.typography.bodySmall)
            TextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            TextField(value = pattern, onValueChange = { pattern = it }, label = { Text("RE2 pattern") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = {
                    viewModel.addSpamRule(name, pattern) { err -> error = err }
                    if (error == null) { name = ""; pattern = "" }
                },
                modifier = Modifier.padding(top = 8.dp),
            ) { Text("Add enabled rule") }
            Text("Test harness", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 16.dp))
            TextField(value = testSender, onValueChange = { testSender = it }, label = { Text("Sample sender") }, modifier = Modifier.fillMaxWidth())
            TextField(value = testBody, onValueChange = { testBody = it }, label = { Text("Sample body") }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            Button(onClick = { viewModel.testSpamRule(testSender, testBody) }, modifier = Modifier.padding(top = 4.dp).testTag("spam_test")) {
                Text("Test rules")
            }
            testResult?.let { Text(it, modifier = Modifier.padding(top = 4.dp).testTag("spam_test_result")) }
            LazyColumn(modifier = Modifier.padding(top = 16.dp)) {
                items(rules, key = { it.id }) { r ->
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text("${r.orderIndex}. ${r.name}  /${r.pattern}/")
                        Text("enabled=${r.enabled}  target=${r.target}", style = MaterialTheme.typography.labelSmall)
                        Row {
                            Button(onClick = { viewModel.toggleSpamRule(r) }) { Text(if (r.enabled) "Disable" else "Enable") }
                            Button(onClick = { viewModel.deleteSpamRule(r.id) }, modifier = Modifier.padding(start = 8.dp)) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
}


/** Red warning shown on the conversation list when inbound MMS retrieve is disabled. */
@Composable
fun MmsDisabledBanner(
    onFix: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onFix)
            .testTag("mms_disabled_banner"),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(
                text = "MMS retrieve is off — you won't receive group or picture messages.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                text = "Tap to enable in MMS settings.",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
fun ImportProgressBanner(
    progress: com.srwalter.sms.common.ImportProgress,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier
            .fillMaxWidth()
            .testTag("import_progress"),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            val total = progress.total
            val phase = progress.phase.ifBlank { "messages" }
            Text(
                text = if (total != null && total > 0) {
                    "Importing $phase… ${progress.processed} / $total"
                } else {
                    "Importing $phase… ${progress.imported} imported"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.testTag("import_progress_label"),
            )
            val fraction = progress.fraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("import_progress_bar"),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .testTag("import_progress_bar"),
                )
            }
            if (progress.imported > 0) {
                Text(
                    text = "${progress.imported} new messages",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
fun ImportHistoryDialog(
    selectedLimit: Int?,
    onSelect: (Int?) -> Unit,
    onConfirm: () -> Unit,
    onSkip: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onSkip,
        title = { Text("Import past messages?") },
        text = {
            Column {
                Text(
                    text = "Choose how many recent messages to import from the system SMS store. " +
                        "Default is ${ImportDefaults.DEFAULT_MESSAGE_LIMIT}. Live messages still work if you skip.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 12.dp),
                )
                ImportDefaults.MESSAGE_LIMIT_PRESETS.forEach { limit ->
                    val selected = selectedLimit == limit
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(limit) }
                            .padding(vertical = 4.dp)
                            .testTag("import_limit_" + (limit?.toString() ?: "all")),
                    ) {
                        RadioButton(selected = selected, onClick = { onSelect(limit) })
                        Text(
                            text = ImportDefaults.label(limit) +
                                if (limit == ImportDefaults.DEFAULT_MESSAGE_LIMIT) " (recommended)" else "",
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm, modifier = Modifier.testTag("import_confirm")) {
                Text("Import")
            }
        },
        dismissButton = {
            TextButton(onClick = onSkip, modifier = Modifier.testTag("import_skip")) {
                Text("Skip for now")
            }
        },
    )
}
