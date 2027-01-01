package com.chapterchain.app.scheduler

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.chapterchain.app.data.settings.AppSettings
import com.chapterchain.app.domain.BatchStatus
import com.chapterchain.app.domain.ScheduleMath
import java.util.concurrent.TimeUnit

/**
 * Sets the alarms behind the 24-hour timer: an exact alarm that starts the run when Full Auto-Run is
 * on, a reminder when it is off, and a periodic WorkManager check in case an alarm is lost.
 */
class AutoRunScheduler(context: Context) {
    private val context = context.applicationContext
    private val alarms = this.context.getSystemService(AlarmManager::class.java)

    fun canScheduleExactAlarms(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    fun apply(settings: AppSettings, unfinished: BatchStatus?, now: Long) {
        alarms.cancel(alarmIntent(AlarmReceiver.ACTION_RUN))
        alarms.cancel(alarmIntent(AlarmReceiver.ACTION_REMIND))
        setWatchdog(settings.fullAutoRun)
        if (settings.autoSchedulePaused) return
        val due = ScheduleMath.nextDueAt(settings.lastFullCycleCompletedAt) ?: return
        if (settings.fullAutoRun) {
            // A run that is waiting for you must not be re-triggered over and over.
            if (unfinished == BatchStatus.PAUSED_USER || unfinished == BatchStatus.PAUSED_ERROR) return
            set(AlarmReceiver.ACTION_RUN, maxOf(due, now + MIN_LEAD_MILLIS))
        } else if (settings.reminderEnabled && due > now) {
            set(AlarmReceiver.ACTION_REMIND, due)
        }
    }

    @SuppressLint("MissingPermission")
    private fun set(action: String, at: Long) {
        val intent = alarmIntent(action)
        if (canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    private fun alarmIntent(action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        action.hashCode(),
        Intent(context, AlarmReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun setWatchdog(enabled: Boolean) {
        val work = WorkManager.getInstance(context)
        if (!enabled) {
            work.cancelUniqueWork(WATCHDOG)
            return
        }
        val request = PeriodicWorkRequestBuilder<WatchdogWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WATCHDOG, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private companion object {
        const val WATCHDOG = "auto-run-watchdog"
        const val MIN_LEAD_MILLIS = 60_000L
    }
}
