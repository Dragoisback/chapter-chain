package com.chapterchain.app.ui.dashboard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.chapterchain.app.AppContainer
import com.chapterchain.app.domain.BatchStatus
import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.domain.Novel
import com.chapterchain.app.domain.NovelStatus
import com.chapterchain.app.domain.RunScope
import com.chapterchain.app.domain.RunTrigger
import com.chapterchain.app.domain.ScheduleMath
import com.chapterchain.app.runner.LiveRun
import com.chapterchain.app.runner.RunCommand
import com.chapterchain.app.service.RunService
import com.chapterchain.app.ui.ConfirmDialog
import com.chapterchain.app.ui.copyToClipboard
import com.chapterchain.app.ui.formatTime
import com.chapterchain.app.ui.novel.NovelEditorDialog
import com.chapterchain.app.ui.openAccountBrowser
import com.chapterchain.app.ui.openExternally
import com.chapterchain.app.ui.rememberNow
import com.chapterchain.app.ui.startRun

private const val WEBVIEW_STORE_PAGE = "https://play.google.com/store/apps/details?id=com.google.android.webview"

/** No editor open. */
private const val CLOSED = 0L
private const val NEW_NOVEL = -1L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    container: AppContainer,
    onOpenError: (Long) -> Unit,
    onOpenAccounts: () -> Unit,
) {
    val viewModel: DashboardViewModel = viewModel { DashboardViewModel(container) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var collapsed by rememberSaveable { mutableStateOf(longArrayOf()) }
    var editorAccount by rememberSaveable { mutableStateOf(CLOSED) }
    var editorNovel by rememberSaveable { mutableStateOf(NEW_NOVEL) }
    var deleting by remember { mutableStateOf<Novel?>(null) }
    var discarding by rememberSaveable { mutableStateOf(false) }

    val live = state.live
    val paused = state.paused
    val idle = viewModel.multiProfileSupported && live == null && paused == null && !state.loading
    val startAll = { context.startRun(RunCommand.Start(RunScope.All, RunTrigger.MANUAL)) }

    Scaffold(topBar = { TopAppBar(title = { Text("Chapter Chain") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!viewModel.multiProfileSupported) {
                item { UnsupportedCard(onUpdate = { context.openExternally(WEBVIEW_STORE_PAGE) }) }
            }
            if (live != null) {
                item {
                    LiveRunCard(live, onPause = viewModel::pause, onStop = { RunService.stop(context) })
                }
            }
            if (paused != null && live == null) {
                item {
                    PausedBanner(
                        paused = paused,
                        sections = state.sections,
                        canResume = viewModel.multiProfileSupported,
                        onResume = { context.startRun(RunCommand.Resume) },
                        onOpenBrowser = { id -> context.openAccountBrowser(id) },
                        onCopy = { report -> context.copyToClipboard("Chapter Chain error log", report) },
                        onDetails = onOpenError,
                        onDiscard = { discarding = true },
                    )
                }
            }
            item {
                val settings = state.settings
                ScheduleCard(settings.lastFullCycleCompletedAt, settings.fullAutoRun, settings.autoSchedulePaused)
            }
            item {
                val anything = state.sections.any { section ->
                    section.account.isEnabled && section.novels.any { it.isEnabled }
                }
                Button(onClick = startAll, enabled = idle && anything, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Text("Start Update")
                }
            }
            if (!state.loading && state.sections.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("No accounts yet.")
                        OutlinedButton(onClick = onOpenAccounts) { Text("Add an account") }
                    }
                }
            }
            state.sections.forEach { section ->
                val account = section.account
                val expanded = account.id !in collapsed
                item(key = "account-${account.id}") {
                    AccountHeader(
                        section = section,
                        expanded = expanded,
                        canRun = idle && section.novels.any { it.isEnabled },
                        onToggle = {
                            collapsed = if (expanded) {
                                collapsed + account.id
                            } else {
                                collapsed.filter { it != account.id }.toLongArray()
                            }
                        },
                        onRun = {
                            context.startRun(RunCommand.Start(RunScope.SingleAccount(account.id), RunTrigger.ACCOUNT))
                        },
                        onAddNovel = {
                            editorNovel = NEW_NOVEL
                            editorAccount = account.id
                        },
                    )
                }
                if (expanded) {
                    items(section.novels, key = { "novel-${it.id}" }) { novel ->
                        NovelCard(
                            novel = novel,
                            canRun = idle,
                            onOpenChapter = {
                                context.openAccountBrowser(novel.accountId, novel.lastVisitedChapterUrl)
                            },
                            onOpenExternally = { context.openExternally(novel.lastVisitedChapterUrl) },
                            onRun = {
                                context.startRun(RunCommand.Start(RunScope.SingleNovel(novel.id), RunTrigger.NOVEL))
                            },
                            onEdit = {
                                editorNovel = novel.id
                                editorAccount = novel.accountId
                            },
                            onToggleEnabled = { viewModel.setNovelEnabled(novel.id, !novel.isEnabled) },
                            onDelete = { deleting = novel },
                        )
                    }
                }
            }
        }
    }

    if (editorAccount != CLOSED && !state.loading) {
        val accounts = state.sections.map { it.account }
        val editing = state.sections.flatMap { it.novels }.firstOrNull { it.id == editorNovel }
        // A novel that vanished while its editor was open just closes the editor.
        if (editorNovel == NEW_NOVEL || editing != null) {
            NovelEditorDialog(
                novel = editing,
                initialAccountId = editorAccount,
                accounts = accounts,
                onSave = { id, form -> container.novels.save(id, form) },
                onDismiss = { editorAccount = CLOSED },
            )
        }
    }

    deleting?.let { novel ->
        ConfirmDialog(
            title = "Delete ${novel.title}?",
            text = "Its saved chapter position is removed. Nothing changes on Wuxiaworld.",
            confirmLabel = "Delete",
            onConfirm = { viewModel.deleteNovel(novel.id) },
            onDismiss = { deleting = null },
        )
    }

    if (discarding) {
        AlertDialog(
            onDismissRequest = { discarding = false },
            title = { Text("Discard the stopped run?") },
            text = {
                Text(
                    "Novels it already finished have moved forward. Starting fresh queues every enabled " +
                        "novel again, so those move forward another round and may spend more currency.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    discarding = false
                    viewModel.discard(thenStart = startAll)
                }) { Text("Discard and start") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        discarding = false
                        viewModel.discard(thenStart = {})
                    }) { Text("Discard only") }
                    TextButton(onClick = { discarding = false }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun UnsupportedCard(onUpdate: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Android System WebView needs updating", style = MaterialTheme.typography.titleMedium)
            Text(
                "This WebView cannot keep accounts in separate profiles, so updates are switched off. " +
                    "Update Android System WebView (or Chrome), then reopen the app.",
            )
            Button(onClick = onUpdate) { Text("Open Play Store") }
        }
    }
}

@Composable
private fun LiveRunCard(live: LiveRun, onPause: () -> Unit, onStop: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val progress = live.progress
            Text(
                progress?.let { "Updating ${it.accountName}" } ?: "Preparing update",
                style = MaterialTheme.typography.titleMedium,
            )
            if (progress == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Text(
                    "${progress.novelTitle} · Chapter ${progress.completed}/${progress.target}" +
                        " · Novel ${progress.itemIndex} of ${progress.itemCount}",
                )
                Text(
                    if (live.pausing) "Pausing after this step" else progress.phase,
                    style = MaterialTheme.typography.bodySmall,
                )
                LinearProgressIndicator(
                    progress = { progress.completed.toFloat() / progress.target.coerceAtLeast(1) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPause, enabled = !live.pausing) { Text("Pause") }
                TextButton(onClick = onStop) { Text("Stop") }
            }
        }
    }
}

@Composable
private fun PausedBanner(
    paused: PausedRun,
    sections: List<AccountSection>,
    canResume: Boolean,
    onResume: () -> Unit,
    onOpenBrowser: (Long) -> Unit,
    onCopy: (String) -> Unit,
    onDetails: (Long) -> Unit,
    onDiscard: () -> Unit,
) {
    val section = sections.firstOrNull { it.account.id == paused.accountId }
    val novel = section?.novels?.firstOrNull { it.id == paused.novelId }
    val where = listOfNotNull(section?.account?.displayName, novel?.title).joinToString(" → ")
    val lead = when (paused.status) {
        BatchStatus.PAUSED_ERROR -> "Paused on"
        BatchStatus.PAUSED_USER -> "Paused at"
        else -> "Interrupted at"
    }
    val done = if (paused.finished == 1) "1 novel" else "${paused.finished} novels"
    val error = paused.error
    val container = if (paused.status == BatchStatus.PAUSED_ERROR) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }

    Card(colors = CardDefaults.cardColors(containerColor = container)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "$lead ${where.ifEmpty { "the run" }} ($done already completed)",
                style = MaterialTheme.typography.titleMedium,
            )
            if (error != null) {
                Text("${error.title}: ${error.message}", maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            Button(onClick = onResume, enabled = canResume, modifier = Modifier.fillMaxWidth()) {
                Text("Resume Update")
            }
            paused.accountId?.let { id ->
                OutlinedButton(onClick = { onOpenBrowser(id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Open Account Browser")
                }
            }
            Row {
                if (error != null) {
                    TextButton(onClick = { onCopy(error.report) }) { Text("Copy Error Log") }
                    TextButton(onClick = { onDetails(error.id) }) { Text("Details") }
                }
                TextButton(onClick = onDiscard) { Text("Discard…") }
            }
        }
    }
}

@Composable
private fun ScheduleCard(lastFullCycleAt: Long?, fullAutoRun: Boolean, paused: Boolean) {
    val now = rememberNow()
    val remaining = ScheduleMath.remainingMillis(lastFullCycleAt, now)
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                when (remaining) {
                    null -> "24-hour timer not started"
                    0L -> "Update ready"
                    else -> "Next update in ${ScheduleMath.formatCountdown(remaining)}"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                when {
                    paused -> "Auto-schedule paused after an error. Resume or discard the stopped run."
                    fullAutoRun -> "Full Auto-Run is on."
                    else -> "Full Auto-Run is off. Tap Start Update when you are ready."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (paused) MaterialTheme.colorScheme.error else Color.Unspecified,
            )
            Text("Last full update: ${formatTime(lastFullCycleAt)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun AccountHeader(
    section: AccountSection,
    expanded: Boolean,
    canRun: Boolean,
    onToggle: () -> Unit,
    onRun: () -> Unit,
    onAddNovel: () -> Unit,
) {
    val account = section.account
    Card(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clickable(onClickLabel = if (expanded) "Collapse" else "Expand", onClick = onToggle)
                .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(account.displayName, style = MaterialTheme.typography.titleMedium)
                val count = if (section.novels.size == 1) "1 novel" else "${section.novels.size} novels"
                val notes = listOfNotNull(
                    count,
                    "switched off".takeIf { !account.isEnabled },
                    "needs email and password".takeIf { !account.hasCredentials },
                )
                Text(notes.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = onRun, enabled = canRun) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Update ${account.displayName}")
            }
            IconButton(onClick = onAddNovel) {
                Icon(Icons.Filled.Add, contentDescription = "Add a novel to ${account.displayName}")
            }
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun NovelCard(
    novel: Novel,
    canRun: Boolean,
    onOpenChapter: () -> Unit,
    onOpenExternally: () -> Unit,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onToggleEnabled: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth().padding(start = 12.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        novel.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(novel)
                        val count = novel.chaptersToUnlockPerRun
                        Text(
                            if (count == 1) "1 chapter per run" else "$count chapters per run",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "Options for ${novel.title}")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        val close = { menu = false }
                        MenuOption("Update this novel", close, onRun, enabled = canRun)
                        MenuOption("Edit", close, onEdit)
                        MenuOption(if (novel.isEnabled) "Switch off" else "Switch on", close, onToggleEnabled)
                        MenuOption("Open in external browser", close, onOpenExternally)
                        MenuOption("Delete", close, onDelete)
                    }
                }
            }
            Text(
                text = chapterLabel(novel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier
                    .clickable(onClickLabel = "Open this chapter", role = Role.Button, onClick = onOpenChapter)
                    .padding(vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun MenuOption(label: String, close: () -> Unit, action: () -> Unit, enabled: Boolean = true) {
    DropdownMenuItem(
        text = { Text(label) },
        enabled = enabled,
        onClick = {
            close()
            action()
        },
    )
}

@Composable
private fun StatusBadge(novel: Novel) {
    val colors = MaterialTheme.colorScheme
    val (label, background) = when {
        novel.status == NovelStatus.ERROR -> "Error" to colors.errorContainer
        !novel.isEnabled -> "Off" to colors.surfaceVariant
        novel.status == NovelStatus.CAUGHT_UP -> "Caught Up" to colors.tertiaryContainer
        else -> "Ready" to colors.primaryContainer
    }
    Surface(color = background, shape = MaterialTheme.shapes.small) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

private fun chapterLabel(novel: Novel): String {
    val number = novel.lastVisitedChapterNumber
    val title = novel.lastVisitedChapterTitle?.takeIf { it.isNotBlank() }
    return when {
        title == null -> number?.let { "Chapter $it" } ?: novel.lastVisitedChapterUrl
        number == null || ChapterUrls.numberFromTitle(title) == number -> title
        else -> "Chapter $number · $title"
    }
}
