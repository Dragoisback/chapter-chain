package com.chapterchain.app.scheduler

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.chapterchain.app.ChapterChainApp
import com.chapterchain.app.domain.AutoAction
import com.chapterchain.app.runner.RunCommand
import com.chapterchain.app.service.RunService

/** Hourly fallback for Full Auto-Run: catches a missed alarm or a run the system cut short. */
class WatchdogWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as ChapterChainApp).container
        val coordinator = container.coordinator
        if (!coordinator.isActive && coordinator.pendingAutoAction() != AutoAction.NONE) {
            if (!RunService.send(applicationContext, RunCommand.Auto)) container.notifications.showTapToRun()
        }
        return Result.success()
    }
}
