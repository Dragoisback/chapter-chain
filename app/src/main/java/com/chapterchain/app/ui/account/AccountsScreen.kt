package com.chapterchain.app.ui.account

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chapterchain.app.AppContainer
import com.chapterchain.app.ChapterChainApp
import com.chapterchain.app.domain.Account
import com.chapterchain.app.ui.ConfirmDialog
import com.chapterchain.app.ui.formatTime
import com.chapterchain.app.ui.openAccountBrowser
import kotlinx.coroutines.launch

private const val CLOSED = 0L
private const val NEW_ACCOUNT = -1L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(container: AppContainer) {
    val context = LocalContext.current
    // Deleting spans the database and the WebView profile, so it must not be cut off by leaving the screen.
    val appScope = (context.applicationContext as ChapterChainApp).scope
    val accounts by remember { container.accounts.observe() }.collectAsStateWithLifecycle(initialValue = null)
    val novels by remember { container.novels.observe() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val live by container.coordinator.live.collectAsStateWithLifecycle()

    var editing by rememberSaveable { mutableStateOf(CLOSED) }
    var deleting by remember { mutableStateOf<Account?>(null) }
    val busy = live != null

    Scaffold(
        topBar = { TopAppBar(title = { Text("Accounts") }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { editing = NEW_ACCOUNT },
                // The button's accessible name comes from the icon: its text is hidden from screen readers.
                icon = { Icon(Icons.Filled.Add, contentDescription = "Add account") },
                text = { Text("Add account") },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!container.profiles.isSupported) {
                item {
                    Text(
                        "Update Android System WebView to use the account browser and run updates.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (busy) {
                item { Text("An update is running. Accounts can be changed once it finishes.") }
            }
            if (accounts?.isEmpty() == true) {
                item { Text("Each account gets its own browser profile, so their sign-ins never mix.") }
            }
            items(accounts.orEmpty(), key = { it.id }) { account ->
                AccountCard(
                    account = account,
                    novelCount = novels.count { it.accountId == account.id },
                    busy = busy,
                    canBrowse = !busy && container.profiles.isSupported,
                    onEnabled = { enabled -> appScope.launch { container.accounts.setEnabled(account.id, enabled) } },
                    onBrowse = { context.openAccountBrowser(account.id) },
                    onEdit = { editing = account.id },
                    onDelete = { deleting = account },
                )
            }
        }
    }

    if (editing != CLOSED && accounts != null) {
        val account = accounts?.firstOrNull { it.id == editing }
        if (editing == NEW_ACCOUNT || account != null) {
            AccountEditorDialog(
                account = account,
                loadEmail = { account?.let { container.accounts.savedEmail(it.id) }.orEmpty() },
                onSave = { id, form -> container.accounts.save(id, form) },
                onDismiss = { editing = CLOSED },
            )
        }
    }

    deleting?.let { account ->
        ConfirmDialog(
            title = "Delete ${account.displayName}?",
            text = "This removes the account, its novels, its saved email and password, and its browser " +
                "profile. It cannot be undone. Your Wuxiaworld account itself is not touched.",
            confirmLabel = "Delete",
            onConfirm = { appScope.launch { container.accounts.delete(account.id) } },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun AccountCard(
    account: Account,
    novelCount: Int,
    busy: Boolean,
    canBrowse: Boolean,
    onEnabled: (Boolean) -> Unit,
    onBrowse: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(account.displayName, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (novelCount == 1) "1 novel" else "$novelCount novels",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = account.isEnabled,
                    onCheckedChange = onEnabled,
                    enabled = !busy,
                    // Nothing on screen labels it, so a screen reader needs the words.
                    modifier = Modifier.semantics { contentDescription = "Include ${account.displayName} in updates" },
                )
            }
            if (!account.hasCredentials) {
                Text("Enter the email and password before updating.", color = MaterialTheme.colorScheme.error)
            }
            Text("Last sign-in: ${formatTime(account.lastForceLoginAt)}", style = MaterialTheme.typography.bodySmall)
            Text(
                "Last daily check-in: ${formatTime(account.lastDailyCheckInAt)}",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(onClick = onBrowse, enabled = canBrowse, modifier = Modifier.fillMaxWidth()) {
                Text("Open Interactive Browser")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onEdit, enabled = !busy) { Text("Edit") }
                TextButton(onClick = onDelete, enabled = !busy) { Text("Delete") }
            }
        }
    }
}
