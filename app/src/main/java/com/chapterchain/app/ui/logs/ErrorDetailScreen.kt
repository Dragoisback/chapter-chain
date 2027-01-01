package com.chapterchain.app.ui.logs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chapterchain.app.AppContainer
import com.chapterchain.app.runner.RunCommand
import com.chapterchain.app.ui.copyToClipboard
import com.chapterchain.app.ui.openAccountBrowser
import com.chapterchain.app.ui.startRun

/** The Error Inspector: the full report, with the actions for getting going again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ErrorDetailScreen(container: AppContainer, logId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val entry by remember(logId) { container.database.logDao().observeError(logId) }
        .collectAsStateWithLifecycle(initialValue = null)
    val stopped by remember { container.database.batchDao().observeUnfinished() }
        .collectAsStateWithLifecycle(initialValue = null)
    val live by container.coordinator.live.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Error details") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        val log = entry
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (log == null) {
                Text("This log is no longer stored.")
            } else {
                Text(log.title, style = MaterialTheme.typography.titleLarge)
                Text(log.message)
                Button(
                    onClick = { context.copyToClipboard("Chapter Chain error log", log.report) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Copy Log") }
                log.accountId?.let { accountId ->
                    OutlinedButton(
                        onClick = { context.openAccountBrowser(accountId) },
                        enabled = live == null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Open Account Browser") }
                }
                if (stopped?.errorLogId == log.id && live == null) {
                    OutlinedButton(
                        onClick = { context.startRun(RunCommand.Resume) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Resume Update") }
                }
                SelectionContainer {
                    Text(
                        log.report,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}
