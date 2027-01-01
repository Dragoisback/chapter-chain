package com.chapterchain.app.ui.logs

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chapterchain.app.AppContainer
import com.chapterchain.app.data.db.ErrorLogEntity
import com.chapterchain.app.data.db.RunLogEntity
import com.chapterchain.app.domain.LogLevel
import com.chapterchain.app.ui.ConfirmDialog
import com.chapterchain.app.ui.copyToClipboard
import com.chapterchain.app.ui.formatTime
import com.chapterchain.app.ui.toast
import com.chapterchain.app.ui.writeText
import kotlinx.coroutines.launch

private const val SHOWN_ERRORS = 200
private const val SHOWN_ACTIVITY = 500

/** Binder transactions are limited, so a very long share is cut to the newest part. */
private const val MAX_SHARE_CHARS = 100_000

private enum class LogFilter(val label: String) { ALL("All"), ERRORS("Errors"), WARNINGS("Warnings"), INFO("Info") }

/** One row of the merged list. */
private sealed interface LogRow {
    val key: String
    val time: Long
    val accountId: Long?

    class Error(val entry: ErrorLogEntity) : LogRow {
        override val key = "e${entry.id}"
        override val time = entry.timestamp
        override val accountId = entry.accountId
    }

    class Activity(val entry: RunLogEntity) : LogRow {
        override val key = "a${entry.id}"
        override val time = entry.timestamp
        override val accountId = entry.accountId
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(container: AppContainer, onOpenError: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = container.database.logDao()
    val errors by remember { dao.observeErrors(SHOWN_ERRORS) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val activity by remember { dao.observeRunLogs(SHOWN_ACTIVITY) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val accounts by remember { container.accounts.observe() }.collectAsStateWithLifecycle(initialValue = emptyList())

    var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var accountFilter by rememberSaveable { mutableStateOf<Long?>(null) }
    var menu by remember { mutableStateOf(false) }
    var accountMenu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }

    val rows = remember(errors, activity, filter, accountFilter) {
        val errorRows = errors.map { LogRow.Error(it) }
        // Each error also has a one-line activity entry, which its full card makes redundant.
        val activityRows = activity.filter { it.level != LogLevel.ERROR }
        val picked = when (filter) {
            LogFilter.ALL -> errorRows + activityRows.map { LogRow.Activity(it) }
            LogFilter.ERRORS -> errorRows
            LogFilter.WARNINGS -> activityRows.filter { it.level == LogLevel.WARN }.map { LogRow.Activity(it) }
            LogFilter.INFO -> activityRows.filter { it.level == LogLevel.INFO }.map { LogRow.Activity(it) }
        }
        picked.filter { accountFilter == null || it.accountId == accountFilter }
            .sortedByDescending { it.time }
    }

    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            scope.launch {
                val text = dao.exportText(System.currentTimeMillis())
                context.toast(if (context.writeText(uri, text)) "Logs exported" else "Could not write the file")
            }
        }
    }

    fun withAllLogs(use: (String) -> Unit) {
        scope.launch { use(dao.exportText(System.currentTimeMillis())) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Logs") },
                actions = {
                    TextButton(onClick = { withAllLogs { context.copyToClipboard("Chapter Chain logs", it) } }) {
                        Text("Copy All")
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "More log actions")
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Export to file") },
                                onClick = {
                                    menu = false
                                    exportFile.launch("chapterchain-logs.txt")
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Share") },
                                onClick = {
                                    menu = false
                                    withAllLogs { share(context, it) }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Clear all logs") },
                                onClick = {
                                    menu = false
                                    clearing = true
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LogFilter.entries.forEach { option ->
                    FilterChip(
                        selected = filter == option,
                        onClick = { filter = option },
                        label = { Text(option.label) },
                    )
                }
                Box {
                    val name = accounts.firstOrNull { it.id == accountFilter }?.displayName
                    FilterChip(
                        selected = name != null,
                        onClick = { accountMenu = true },
                        label = { Text(name ?: "Any account") },
                    )
                    DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Any account") },
                            onClick = {
                                accountFilter = null
                                accountMenu = false
                            },
                        )
                        accounts.forEach { account ->
                            DropdownMenuItem(
                                text = { Text(account.displayName) },
                                onClick = {
                                    accountFilter = account.id
                                    accountMenu = false
                                },
                            )
                        }
                    }
                }
            }
            if (rows.isEmpty()) {
                Text("Nothing logged yet.", modifier = Modifier.padding(24.dp))
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rows, key = { it.key }) { row ->
                    when (row) {
                        is LogRow.Error -> ErrorCard(
                            entry = row.entry,
                            onCopy = { context.copyToClipboard("Chapter Chain error log", row.entry.report) },
                            onView = { onOpenError(row.entry.id) },
                        )

                        is LogRow.Activity -> ActivityCard(
                            entry = row.entry,
                            onCopy = { context.copyToClipboard("Chapter Chain log", row.entry.asText()) },
                        )
                    }
                }
            }
        }
    }

    if (clearing) {
        ConfirmDialog(
            title = "Clear all logs?",
            text = "Every error report and activity entry is deleted. Accounts, novels and any stopped " +
                "run are kept.",
            confirmLabel = "Clear",
            onConfirm = {
                scope.launch {
                    dao.clearErrors()
                    dao.clearRunLogs()
                }
            },
            onDismiss = { clearing = false },
        )
    }
}

@Composable
private fun ErrorCard(entry: ErrorLogEntity, onCopy: () -> Unit, onView: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
            Text(entry.title, style = MaterialTheme.typography.titleSmall)
            Text(formatTime(entry.timestamp), style = MaterialTheme.typography.labelSmall)
            val where = listOfNotNull(entry.accountName, entry.novelTitle).joinToString(" → ")
            if (where.isNotEmpty()) Text(where, style = MaterialTheme.typography.bodySmall)
            Text(entry.message, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Row {
                TextButton(onClick = onCopy) { Text("Copy Log") }
                TextButton(onClick = onView) { Text("View") }
            }
        }
    }
}

@Composable
private fun ActivityCard(entry: RunLogEntity, onCopy: () -> Unit) {
    OutlinedCard {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            Text(
                "${formatTime(entry.timestamp)} · ${entry.level.name}",
                style = MaterialTheme.typography.labelSmall,
            )
            Text(entry.message, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onCopy) { Text("Copy Log") }
        }
    }
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text.take(MAX_SHARE_CHARS))
    context.startActivity(Intent.createChooser(send, "Share logs"))
}
