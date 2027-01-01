package com.chapterchain.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.chapterchain.app.AppContainer
import com.chapterchain.app.BuildConfig
import com.chapterchain.app.ChapterChainApp
import com.chapterchain.app.data.settings.AppSettings
import com.chapterchain.app.domain.DelayRange
import com.chapterchain.app.domain.RunSettings
import com.chapterchain.app.domain.ScheduleMath
import com.chapterchain.app.ui.ConfirmDialog
import com.chapterchain.app.ui.readText
import com.chapterchain.app.ui.toast
import com.chapterchain.app.ui.writeText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDate

private const val MAX_BACKUP_BYTES = 2 * 1024 * 1024

/** What Android currently allows the app to do. */
private data class Permissions(val exactAlarms: Boolean, val battery: Boolean, val notifications: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer) {
    val context = LocalContext.current
    val appScope = (context.applicationContext as ChapterChainApp).scope
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    var permissions by remember { mutableStateOf(readPermissions(context, container)) }
    var setup by remember { mutableStateOf(false) }
    var confirmOverdue by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<Uri?>(null) }
    var importResult by remember { mutableStateOf<String?>(null) }

    // Coming back from Android's settings screens, look again and re-set the alarm.
    LifecycleResumeEffect(Unit) {
        permissions = readPermissions(context, container)
        appScope.launch { container.coordinator.reschedule() }
        onPauseOrDispose { }
    }

    /** Saves a change and brings the alarms in line with it. */
    fun change(save: suspend () -> Unit) {
        appScope.launch {
            save()
            container.coordinator.reschedule()
        }
    }

    fun enableAutoRun(current: AppSettings) {
        change { container.settings.setFullAutoRun(true) }
        if (!current.setupPromptSeen) setup = true
    }

    fun toggleAutoRun(on: Boolean, current: AppSettings) {
        val overdue = !current.autoSchedulePaused &&
            ScheduleMath.isDue(current.lastFullCycleCompletedAt, System.currentTimeMillis())
        when {
            !on -> change { container.settings.setFullAutoRun(false) }
            overdue -> confirmOverdue = true
            else -> enableAutoRun(current)
        }
    }

    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val json = container.backups.export(System.currentTimeMillis())
                context.toast(if (context.writeText(uri, json)) "Backup saved" else "Could not write the file")
            }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        importing = uri
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }) }) { padding ->
        val current = settings ?: return@Scaffold
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Heading("Scheduling")
            SwitchRow(
                title = "Full Auto-Run",
                detail = "Start an update by itself 24 hours after the last full one.",
                checked = current.fullAutoRun,
                onChange = { on -> toggleAutoRun(on, current) },
            )
            if (current.fullAutoRun && current.lastFullCycleCompletedAt == null) {
                Text(
                    "The first automatic run comes 24 hours after your next full update.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SwitchRow(
                title = "Reminder when an update is ready",
                detail = "A quiet notification after 24 hours, while Full Auto-Run is off.",
                checked = current.reminderEnabled,
                enabled = !current.fullAutoRun,
                onChange = { on -> change { container.settings.setReminderEnabled(on) } },
            )
            if (current.autoSchedulePaused) {
                Text("Auto-schedule is paused after an error.", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { change { container.settings.setAutoSchedulePaused(false) } }) {
                    Text("Resume schedule")
                }
            }
            PermissionRow("Notifications", permissions.notifications, "Needed to tell you about errors.") {
                context.openSystem(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
            if (current.fullAutoRun) {
                AutoRunPermissions(context, permissions)
            }

            HorizontalDivider()
            Heading("Delays and timeouts")
            TimingForm(current.run) { run -> change { container.settings.setRunSettings(run) } }

            HorizontalDivider()
            Heading("Backup")
            Text(
                "A backup holds account names, novels, chapter positions and settings. It never holds " +
                    "emails, passwords or sign-ins.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { exporter.launch("chapterchain-backup-${LocalDate.now()}.json") }) {
                    Text("Export")
                }
                OutlinedButton(
                    onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                ) { Text("Import") }
            }

            HorizontalDivider()
            Text("Chapter Chain ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
        }
    }

    if (confirmOverdue) {
        ConfirmDialog(
            title = "An update is overdue",
            text = "Turning on Full Auto-Run starts one within about a minute.",
            confirmLabel = "Turn on",
            onConfirm = { settings?.let(::enableAutoRun) },
            onDismiss = { confirmOverdue = false },
        )
    }

    if (setup) {
        val close = {
            setup = false
            change { container.settings.setSetupPromptSeen() }
        }
        AlertDialog(
            onDismissRequest = close,
            title = { Text("One-time setup") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("To start on time while the phone is idle, Android has to allow two things.")
                    AutoRunPermissions(context, permissions)
                }
            },
            confirmButton = { TextButton(onClick = close) { Text("Done") } },
        )
    }

    importing?.let { uri ->
        ConfirmDialog(
            title = "Import this backup?",
            text = "Accounts are matched by name and novels by title address. A match takes the chapter " +
                "position in the file. Nothing is deleted, and Full Auto-Run is left off.",
            confirmLabel = "Import",
            onConfirm = {
                scope.launch {
                    importResult = runImport(context, container, uri)
                    container.coordinator.reschedule()
                }
            },
            onDismiss = { importing = null },
        )
    }

    importResult?.let { message ->
        AlertDialog(
            onDismissRequest = { importResult = null },
            title = { Text("Import") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { importResult = null }) { Text("OK") } },
        )
    }
}

private suspend fun runImport(context: Context, container: AppContainer, uri: Uri): String = try {
    val text = context.readText(uri, MAX_BACKUP_BYTES)
    if (text == null) {
        "Could not read that file."
    } else {
        val summary = container.backups.import(text)
        "Accounts added: ${summary.accountsAdded}. Novels added: ${summary.novelsAdded}, " +
            "updated: ${summary.novelsUpdated}. New accounts stay switched off until you enter their " +
            "email and password."
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    e.message ?: "The import failed."
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun SwitchRow(
    title: String,
    detail: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun PermissionRow(title: String, granted: Boolean, why: String, onOpen: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("$title: ${if (granted) "allowed" else "not allowed"}")
            Text(why, style = MaterialTheme.typography.bodySmall)
        }
        if (!granted) TextButton(onClick = onOpen) { Text("Allow") }
    }
}

@Composable
private fun AutoRunPermissions(context: Context, permissions: Permissions) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PermissionRow("Exact alarms", permissions.exactAlarms, "Without it, runs can start late.") {
            context.openSystem(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
            )
        }
        PermissionRow("Unrestricted battery", permissions.battery, "Without it, Android may block the start.") {
            context.openSystem(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        }
    }
}

@Composable
private fun TimingForm(saved: RunSettings, onSave: (RunSettings) -> Unit) {
    var intraMin by remember(saved) { mutableStateOf(saved.intraDelay.minSeconds.toString()) }
    var intraMax by remember(saved) { mutableStateOf(saved.intraDelay.maxSeconds.toString()) }
    var interMin by remember(saved) { mutableStateOf(saved.interDelay.minSeconds.toString()) }
    var interMax by remember(saved) { mutableStateOf(saved.interDelay.maxSeconds.toString()) }
    var checkIn by remember(saved) { mutableStateOf(saved.checkInPauseSeconds.toString()) }
    var timeout by remember(saved) { mutableStateOf(saved.hydrationTimeoutSeconds.toString()) }
    var settle by remember(saved) { mutableStateOf(saved.settleDelaySeconds.toString()) }
    var words by remember(saved) { mutableStateOf(saved.minChapterWords.toString()) }
    var relogin by remember(saved) { mutableStateOf(saved.reloginIntervalDays.toString()) }
    var errors by remember(saved) { mutableStateOf(emptyList<String>()) }
    val context = LocalContext.current

    fun save() {
        val values = listOf(intraMin, intraMax, interMin, interMax, checkIn, timeout, settle, words, relogin)
            .map { it.trim().toIntOrNull() }
        if (values.any { it == null }) {
            errors = listOf("Every field needs a whole number.")
            return
        }
        val n = values.filterNotNull()
        val run = RunSettings(
            intraDelay = DelayRange(n[0], n[1]),
            interDelay = DelayRange(n[2], n[3]),
            checkInPauseSeconds = n[4],
            hydrationTimeoutSeconds = n[5],
            settleDelaySeconds = n[6],
            minChapterWords = n[7],
            reloginIntervalDays = n[8],
        )
        errors = run.validationErrors()
        if (errors.isEmpty()) {
            onSave(run)
            context.toast("Saved")
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Chapter delay min (s)", intraMin, Modifier.weight(1f)) { intraMin = it }
            NumberField("Chapter delay max (s)", intraMax, Modifier.weight(1f)) { intraMax = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField("Novel delay min (s)", interMin, Modifier.weight(1f)) { interMin = it }
            NumberField(
                "Novel delay max (s)",
                interMax,
                Modifier.weight(1f),
                "${RunSettings.MAX_INTER_NOVEL_SECONDS} at most",
            ) { interMax = it }
        }
        NumberField("Check-in pause (s)", checkIn, Modifier.fillMaxWidth()) { checkIn = it }
        NumberField("Chapter load timeout (s)", timeout, Modifier.fillMaxWidth()) { timeout = it }
        NumberField("Wait after each unlock (s)", settle, Modifier.fillMaxWidth()) { settle = it }
        NumberField(
            "Minimum words in a chapter",
            words,
            Modifier.fillMaxWidth(),
            "Anything shorter is treated as a locked preview.",
        ) { words = it }
        NumberField("Force re-login every (days)", relogin, Modifier.fillMaxWidth()) { relogin = it }
        errors.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = ::save) { Text("Save") }
            TextButton(
                onClick = {
                    errors = emptyList()
                    onSave(RunSettings())
                    context.toast("Defaults restored")
                },
            ) { Text("Restore defaults") }
        }
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    modifier: Modifier,
    note: String? = null,
    onChange: (String) -> Unit,
) {
    val support: (@Composable () -> Unit)? = note?.let { text -> { Text(text) } }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        supportingText = support,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = modifier,
    )
}

private fun readPermissions(context: Context, container: AppContainer) = Permissions(
    exactAlarms = container.scheduler.canScheduleExactAlarms(),
    battery = context.getSystemService(PowerManager::class.java)
        .isIgnoringBatteryOptimizations(context.packageName),
    notifications = NotificationManagerCompat.from(context).areNotificationsEnabled(),
)

private fun Context.openSystem(intent: Intent) {
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        toast("Open this in Android Settings")
    }
}
