package com.chapterchain.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.chapterchain.app.MainActivity
import com.chapterchain.app.R
import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.domain.ErrorReport
import com.chapterchain.app.domain.RunProgress

class Notifications(context: Context) {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)

    fun createChannels() {
        val system = context.getSystemService(NotificationManager::class.java)
        system.createNotificationChannel(
            NotificationChannel(RUN, context.getString(R.string.channel_run), NotificationManager.IMPORTANCE_LOW),
        )
        system.createNotificationChannel(
            NotificationChannel(ERRORS, context.getString(R.string.channel_errors), NotificationManager.IMPORTANCE_HIGH),
        )
        system.createNotificationChannel(
            NotificationChannel(
                SCHEDULE,
                context.getString(R.string.channel_schedule),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    fun running(progress: RunProgress?, pausing: Boolean): Notification {
        val builder = NotificationCompat.Builder(context, RUN)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(progress?.accountName?.let { "Updating $it" } ?: "Preparing update")
            .setContentIntent(open(REQUEST_OPEN) {})
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (progress != null) {
            val phase = if (pausing) "Pausing after this step" else progress.phase
            val text = "${progress.novelTitle} · ${progress.completed}/${progress.target} · $phase"
            builder.setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSubText("Novel ${progress.itemIndex} of ${progress.itemCount}")
                .setProgress(progress.target, progress.completed, false)
        }
        if (!pausing) builder.addAction(0, "Pause", service(RunService.ACTION_PAUSE))
        builder.addAction(0, "Stop", service(RunService.ACTION_STOP))
        return builder.build()
    }

    fun showRunning(progress: RunProgress?, pausing: Boolean) = post(ID_RUNNING, running(progress, pausing))

    fun showError(report: ErrorReport, logId: Long) {
        val chapter = report.diagnostics.targetUrl ?: report.diagnostics.currentUrl
        val where = listOfNotNull(
            report.accountName,
            report.novelTitle,
            ChapterUrls.parse(chapter)?.let { ChapterUrls.chapterTitleFromSlug(it.chapterSlug) },
        ).joinToString(" → ")
        val text = listOf(where, report.message).filter { it.isNotBlank() }.joinToString("\n")
        post(
            ID_ERROR,
            NotificationCompat.Builder(context, ERRORS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Update stopped: ${report.category.title}")
                .setContentText(where.ifBlank { report.message })
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setContentIntent(open(REQUEST_ERROR) { putExtra(MainActivity.EXTRA_ERROR_LOG_ID, logId) })
                .build(),
        )
    }

    fun showCompleted() = post(ID_DONE, schedule("Update finished", "All queued novels are done.") {})

    fun showReminder() =
        post(ID_REMINDER, schedule("Update ready", "24 hours have passed since your last full update.") {})

    /** Used when Android will not let the app start the run from the background. */
    fun showTapToRun() = post(
        ID_REMINDER,
        schedule("Update due", "Android blocked the automatic start. Tap to run it now.") {
            putExtra(MainActivity.EXTRA_RUN_DUE, true)
        },
    )

    fun showUnsupported() = post(
        ID_ERROR,
        schedule("Cannot run", "Update Android System WebView, then try again.") {},
    )

    fun clearError() = manager.cancel(ID_ERROR)

    private fun schedule(title: String, text: String, extras: Intent.() -> Unit): Notification =
        NotificationCompat.Builder(context, SCHEDULE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open(title.hashCode(), extras))
            .build()

    private fun open(requestCode: Int, extras: Intent.() -> Unit): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply(extras),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun service(action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        action.hashCode(),
        Intent(context, RunActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    @SuppressLint("MissingPermission")
    private fun post(id: Int, notification: Notification) {
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // Permission withdrawn between the check and the call.
        }
    }

    companion object {
        const val ID_RUNNING = 1
        private const val ID_ERROR = 2
        private const val ID_REMINDER = 3
        private const val ID_DONE = 4
        private const val REQUEST_OPEN = 1
        private const val REQUEST_ERROR = 2
        private const val RUN = "run"
        private const val ERRORS = "errors"
        private const val SCHEDULE = "schedule"
    }
}
