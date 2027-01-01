package com.chapterchain.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.chapterchain.app.ChapterChainApp

/**
 * Handles Pause and Stop taps from the ongoing notification without calling startService() on a
 * service that may have already finished in the background.
 */
class RunActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as ChapterChainApp
        when (intent.action) {
            RunService.ACTION_PAUSE -> {
                app.container.coordinator.requestPause()
                val live = app.container.coordinator.live.value
                if (live != null) app.container.notifications.showRunning(live.progress, live.pausing)
            }

            RunService.ACTION_STOP -> {
                app.container.coordinator.requestStop()
                RunService.stop(context)
            }
        }
    }
}
