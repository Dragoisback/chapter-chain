package com.chapterchain.app.domain

import java.util.Locale

enum class AutoAction { NONE, START, RESUME_INTERRUPTED }

/** The 24-hour timer. It counts from the end of the last run that covered every account. */
object ScheduleMath {
    const val CYCLE_MILLIS: Long = 24L * 60 * 60 * 1000

    fun nextDueAt(lastFullCycleAt: Long?): Long? = lastFullCycleAt?.let { it + CYCLE_MILLIS }

    fun remainingMillis(lastFullCycleAt: Long?, now: Long): Long? =
        nextDueAt(lastFullCycleAt)?.let { (it - now).coerceAtLeast(0L) }

    fun isDue(lastFullCycleAt: Long?, now: Long): Boolean = remainingMillis(lastFullCycleAt, now) == 0L

    /** What an automatic trigger should do. A run that stopped on error or was paused waits for you. */
    fun autoAction(
        fullAutoRun: Boolean,
        paused: Boolean,
        unfinished: BatchStatus?,
        lastFullCycleAt: Long?,
        now: Long,
    ): AutoAction = when {
        !fullAutoRun || paused -> AutoAction.NONE
        unfinished == BatchStatus.RUNNING -> AutoAction.RESUME_INTERRUPTED
        unfinished != null && unfinished.isUnfinished -> AutoAction.NONE
        isDue(lastFullCycleAt, now) -> AutoAction.START
        else -> AutoAction.NONE
    }

    fun formatCountdown(millis: Long): String {
        val total = (millis.coerceAtLeast(0L) + 999) / 1000
        return String.format(Locale.ROOT, "%02dh %02dm %02ds", total / 3600, total % 3600 / 60, total % 60)
    }
}
