package com.chapterchain.app.runner

import androidx.room.withTransaction
import com.chapterchain.app.data.db.AppDatabase
import com.chapterchain.app.data.db.ErrorLogEntity
import com.chapterchain.app.data.db.RunBatchEntity
import com.chapterchain.app.data.db.RunLogEntity
import com.chapterchain.app.data.db.RunQueueItemEntity
import com.chapterchain.app.domain.Account
import com.chapterchain.app.domain.BatchStatus
import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.domain.Credentials
import com.chapterchain.app.domain.DeviceDetails
import com.chapterchain.app.domain.DiagnosticFormatter
import com.chapterchain.app.domain.ErrorReport
import com.chapterchain.app.domain.FailureCategory
import com.chapterchain.app.domain.LogLevel
import com.chapterchain.app.domain.Novel
import com.chapterchain.app.domain.NovelStatus
import com.chapterchain.app.domain.PlannedItem
import com.chapterchain.app.domain.QueueItem
import com.chapterchain.app.domain.QueueStatus
import com.chapterchain.app.domain.Redaction
import com.chapterchain.app.domain.RunBatch
import com.chapterchain.app.domain.RunClock
import com.chapterchain.app.domain.RunFailure
import com.chapterchain.app.domain.RunStore
import com.chapterchain.app.domain.RunTrigger
import com.chapterchain.app.domain.VerifiedChapter
import com.chapterchain.app.security.CredentialCipher
import com.chapterchain.app.security.SealedCredentials

class RoomRunStore(
    private val db: AppDatabase,
    private val cipher: CredentialCipher,
    private val deviceDetails: () -> DeviceDetails,
    private val clock: RunClock = SystemRunClock,
) : RunStore {

    override suspend fun batch(id: Long): RunBatch? = db.batchDao().batch(id)?.toDomain()

    override suspend fun unfinishedBatch(): RunBatch? = db.batchDao().unfinished()?.toDomain()

    override suspend fun createBatch(trigger: RunTrigger, createdAt: Long, items: List<PlannedItem>): Long =
        db.withTransaction {
            val batchId = db.batchDao().insertBatch(
                RunBatchEntity(trigger = trigger, status = BatchStatus.RUNNING, createdAt = createdAt),
            )
            db.batchDao().insertItems(
                items.mapIndexed { index, item ->
                    RunQueueItemEntity(
                        batchId = batchId,
                        accountId = item.accountId,
                        novelId = item.novelId,
                        position = index,
                        targetChapters = item.targetChapters,
                    )
                },
            )
            db.batchDao().trim(KEEP_BATCHES)
            batchId
        }

    override suspend fun items(batchId: Long): List<QueueItem> = db.batchDao().items(batchId).map { it.toDomain() }

    override suspend fun accounts(): List<Account> = db.accountDao().all().map { it.toDomain() }

    override suspend fun novels(): List<Novel> = db.novelDao().all().map { it.toDomain() }

    override suspend fun account(id: Long): Account? = db.accountDao().byId(id)?.toDomain()

    override suspend fun novel(id: Long): Novel? = db.novelDao().byId(id)?.toDomain()

    override suspend fun credentials(accountId: Long): Credentials? {
        val row = db.accountDao().byId(accountId) ?: return null
        if (!row.hasCredentials) return null
        return try {
            cipher.open(
                row.profileName,
                SealedCredentials(row.encryptedEmail!!, row.encryptedPassword!!, row.encryptionIv!!),
            )
        } catch (e: Exception) {
            throw RunFailure(
                FailureCategory.MISSING_CREDENTIALS,
                "The saved password for ${row.displayName} can no longer be decrypted. Enter it again.",
                cause = e,
            )
        }
    }

    override suspend fun setBatchStatus(batchId: Long, status: BatchStatus, errorLogId: Long?, finishedAt: Long?) =
        db.batchDao().setBatchStatus(batchId, status, errorLogId, finishedAt)

    override suspend fun setItemStatus(itemId: Long, status: QueueStatus, errorLogId: Long?) =
        db.batchDao().setItemStatus(itemId, status, errorLogId)

    override suspend fun advanceChapter(
        itemId: Long,
        novelId: Long,
        expectedUrl: String,
        chapter: VerifiedChapter,
        now: Long,
    ): Boolean = db.withTransaction {
        val novel = db.novelDao().byId(novelId)
        if (novel == null || novel.lastVisitedChapterUrl != expectedUrl) {
            false
        } else {
            // Take the site's own novel name the first time, unless it has been edited by hand.
            val title = chapter.novelTitle
                ?.takeIf { it.isNotBlank() && novel.title == ChapterUrls.titleFromSlug(novel.novelSlug) }
                ?: novel.title
            db.novelDao().update(
                novel.copy(
                    title = title,
                    lastVisitedChapterUrl = chapter.url,
                    lastVisitedChapterNumber = chapter.number,
                    lastVisitedChapterTitle = chapter.title,
                    status = NovelStatus.IDLE,
                    lastRunTimestamp = now,
                ),
            )
            db.batchDao().countChapter(itemId)
            true
        }
    }

    override suspend fun setNovelStatus(novelId: Long, status: NovelStatus, lastRunAt: Long) =
        db.novelDao().setStatus(novelId, status, lastRunAt)

    override suspend fun recordForcedLogin(accountId: Long, at: Long) =
        db.accountDao().setLastForceLogin(accountId, at)

    override suspend fun recordCheckIn(accountId: Long, at: Long) = db.accountDao().setLastCheckIn(accountId, at)

    override suspend fun log(level: LogLevel, message: String, accountId: Long?, novelId: Long?, batchId: Long?) {
        db.logDao().insertRun(
            RunLogEntity(
                timestamp = clock.now(),
                level = level,
                message = Redaction.scrub(message),
                accountId = accountId,
                novelId = novelId,
                batchId = batchId,
            ),
        )
        db.logDao().trimRunLogs(KEEP_RUN_LOGS)
    }

    override suspend fun saveError(report: ErrorReport): Long {
        val d = report.diagnostics
        val id = db.logDao().insertError(
            ErrorLogEntity(
                timestamp = report.timestamp,
                category = report.category.name,
                title = report.category.title,
                message = Redaction.scrub(report.message),
                accountId = report.accountId,
                accountName = report.accountName,
                novelId = report.novelId,
                novelTitle = report.novelTitle,
                batchId = report.batchId,
                currentUrl = d.currentUrl?.let { Redaction.scrub(it) },
                targetUrl = d.targetUrl?.let { Redaction.scrub(it) },
                completedChapters = report.completedChapters,
                targetChapters = report.targetChapters,
                report = DiagnosticFormatter.format(report, deviceDetails()),
            ),
        )
        db.logDao().trimErrors(KEEP_ERRORS)
        log(
            LogLevel.ERROR,
            "${report.category.title}: ${report.message}",
            report.accountId,
            report.novelId,
            report.batchId,
        )
        return id
    }

    private companion object {
        const val KEEP_BATCHES = 50
        const val KEEP_ERRORS = 500
        const val KEEP_RUN_LOGS = 2000
    }
}
