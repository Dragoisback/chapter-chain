package com.chapterchain.app.ui.logs

import com.chapterchain.app.data.db.LogDao
import com.chapterchain.app.data.db.RunLogEntity
import com.chapterchain.app.domain.DiagnosticFormatter
import com.chapterchain.app.domain.LogLevel

/** One activity entry as text, for copying and exporting. */
fun RunLogEntity.asText(): String = "${DiagnosticFormatter.timestamp(timestamp)} ${level.name} $message"

/** Everything that is kept, newest first. Stored text is already redacted. */
suspend fun LogDao.exportText(now: Long): String {
    val errors = allErrors().asReversed()
    // Each error also has a one-line activity entry, which its full report makes redundant.
    val activity = allRunLogs().asReversed().filter { it.level != LogLevel.ERROR }
    return buildString {
        appendLine("Chapter Chain logs, exported ${DiagnosticFormatter.timestamp(now)}")
        appendLine()
        appendLine("==== Errors (${errors.size}) ====")
        errors.forEach {
            appendLine(it.report)
            appendLine()
        }
        appendLine("==== Activity (${activity.size}) ====")
        activity.forEach { appendLine(it.asText()) }
    }
}
