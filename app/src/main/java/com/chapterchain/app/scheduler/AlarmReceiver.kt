package com.chapterchain.app.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.chapterchain.app.ChapterChainApp
import com.chapterchain.app.runner.RunCommand
import com.chapterchain.app.service.RunService

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as ChapterChainApp
        when (intent.action) {
            ACTION_RUN -> {
                // An exact alarm may start a foreground service; an inexact one may not.
                if (!RunService.send(context, RunCommand.Auto)) app.container.notifications.showTapToRun()
            }

            ACTION_REMIND -> app.container.notifications.showReminder()
        }
    }

    companion object {
        const val ACTION_RUN = "com.chapterchain.app.action.AUTO_RUN"
        const val ACTION_REMIND = "com.chapterchain.app.action.REMIND"
    }
}
