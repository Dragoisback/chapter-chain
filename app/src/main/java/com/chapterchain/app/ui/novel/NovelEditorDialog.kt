package com.chapterchain.app.ui.novel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.chapterchain.app.data.NovelForm
import com.chapterchain.app.domain.Account
import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.domain.Novel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Adds a novel, or edits one. Nothing is loaded from the site, so nothing can be spent here. */
@Composable
fun NovelEditorDialog(
    novel: Novel?,
    initialAccountId: Long,
    accounts: List<Account>,
    onSave: suspend (Long?, NovelForm) -> Unit,
    onDismiss: () -> Unit,
) {
    var accountId by rememberSaveable { mutableStateOf(novel?.accountId ?: initialAccountId) }
    var url by rememberSaveable { mutableStateOf(novel?.lastVisitedChapterUrl.orEmpty()) }
    var title by rememberSaveable { mutableStateOf(novel?.title.orEmpty()) }
    var number by rememberSaveable { mutableStateOf(novel?.lastVisitedChapterNumber?.toString().orEmpty()) }
    var perRun by rememberSaveable { mutableStateOf((novel?.chaptersToUnlockPerRun ?: 1).toString()) }
    var enabled by rememberSaveable { mutableStateOf(novel?.isEnabled ?: true) }
    var titleTyped by rememberSaveable { mutableStateOf(false) }
    var numberTyped by rememberSaveable { mutableStateOf(false) }
    var accountMenu by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    /** Fills in what the link says, without overwriting anything typed by hand. */
    fun onUrlChange(text: String) {
        url = text
        error = null
        val ref = ChapterUrls.parse(text) ?: return
        if (!numberTyped) number = ChapterUrls.chapterNumber(ref.chapterSlug)?.toString().orEmpty()
        if (!titleTyped) {
            val sameNovel = novel != null && novel.novelSlug.equals(ref.novelSlug, ignoreCase = true)
            title = if (sameNovel) novel?.title.orEmpty() else ChapterUrls.titleFromSlug(ref.novelSlug)
        }
    }

    fun save() {
        saving = true
        scope.launch {
            try {
                val form = NovelForm(accountId, url, title, number, perRun.trim().toIntOrNull() ?: 0, enabled)
                onSave(novel?.id, form)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not save."
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        // Without these the dialog does not shrink for the keyboard on recent Android, and Save ends up under it.
        modifier = Modifier.safeDrawingPadding(),
        properties = DialogProperties(decorFitsSystemWindows = false),
        title = { Text(if (novel == null) "Add novel" else "Edit novel") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box {
                    OutlinedButton(onClick = { accountMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        val name = accounts.firstOrNull { it.id == accountId }?.displayName ?: "Choose"
                        Text("Account: $name", modifier = Modifier.weight(1f))
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = accountMenu, onDismissRequest = { accountMenu = false }) {
                        accounts.forEach { account ->
                            DropdownMenuItem(
                                text = { Text(account.displayName) },
                                onClick = {
                                    accountId = account.id
                                    accountMenu = false
                                },
                            )
                        }
                    }
                }
                if (novel != null && accountId != novel.accountId) {
                    Text(
                        "The new account opens the saved chapter on its next run. If it has not unlocked " +
                            "that chapter yet, opening it spends currency and does not count toward the quota.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                val badLink = url.isNotBlank() && ChapterUrls.parse(url) == null
                OutlinedTextField(
                    value = url,
                    onValueChange = ::onUrlChange,
                    label = { Text("Last visited chapter link") },
                    isError = badLink,
                    supportingText = {
                        Text(
                            if (badLink) {
                                "Use a link like https://www.wuxiaworld.com/novel/<novel>/<chapter>"
                            } else {
                                "Use a chapter this account has already opened, so nothing extra is spent."
                            },
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        titleTyped = it.isNotEmpty()
                    },
                    label = { Text("Novel name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = number,
                    onValueChange = {
                        number = it
                        numberTyped = it.isNotEmpty()
                    },
                    label = { Text("Chapter number (optional)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = perRun,
                    onValueChange = { perRun = it },
                    label = { Text("Chapters to unlock per run") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Include in updates", modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = ::save, enabled = !saving) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
