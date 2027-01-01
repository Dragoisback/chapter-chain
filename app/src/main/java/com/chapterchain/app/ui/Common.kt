package com.chapterchain.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.chapterchain.app.runner.RunCommand
import com.chapterchain.app.service.RunService
import com.chapterchain.app.ui.account.BrowserActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** Binder transactions are limited to about 1 MB, so very long copies are cut. */
private const val MAX_CLIPBOARD_CHARS = 200_000

fun Context.toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

fun Context.copyToClipboard(label: String, text: String) {
    val cut = text.length > MAX_CLIPBOARD_CHARS
    val clip = ClipData.newPlainText(label, if (cut) text.take(MAX_CLIPBOARD_CHARS) else text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) }
    }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    toast(if (cut) "Copied the newest part. Use Export for everything." else "Copied to clipboard")
}

fun Context.openExternally(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        toast("No browser is installed")
    }
}

/** Opens a visible browser signed in as one account. */
fun Context.openAccountBrowser(accountId: Long, url: String? = null) =
    startActivity(BrowserActivity.intent(this, accountId, url))

/** Starts or resumes a run, saying so if Android refuses. */
fun Context.startRun(command: RunCommand) {
    if (!RunService.send(this, command)) toast("Android would not start the run. Try again with the app open.")
}

/** Writes a document picked with the system file picker. Returns false if that failed. */
suspend fun Context.writeText(uri: Uri, text: String): Boolean = withContext(Dispatchers.IO) {
    try {
        contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } != null
    } catch (e: IOException) {
        false
    } catch (e: SecurityException) {
        false
    }
}

/** Reads a picked document. Returns null if it cannot be read or is larger than [maxBytes]. */
suspend fun Context.readText(uri: Uri, maxBytes: Int): String? = withContext(Dispatchers.IO) {
    try {
        contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (out.size() <= maxBytes) {
                val read = input.read(buffer)
                if (read < 0) return@use out.toString("UTF-8")
                out.write(buffer, 0, read)
            }
            null
        }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }
}

fun formatTime(millis: Long?): String =
    millis?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it)) } ?: "never"

/** The current time, refreshed every second, for countdowns. */
@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now
}

@Composable
fun ConfirmDialog(
    title: String,
    text: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm()
                onDismiss()
            }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
