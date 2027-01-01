package com.chapterchain.app.data.backup

import androidx.room.withTransaction
import com.chapterchain.app.data.FormException
import com.chapterchain.app.data.db.AccountEntity
import com.chapterchain.app.data.db.AppDatabase
import com.chapterchain.app.data.db.NovelEntity
import com.chapterchain.app.data.settings.SettingsRepository
import com.chapterchain.app.webview.ProfileManager

data class ImportSummary(val accountsAdded: Int, val novelsAdded: Int, val novelsUpdated: Int)

class BackupManager(
    private val db: AppDatabase,
    private val settings: SettingsRepository,
    private val profiles: ProfileManager,
) {
    suspend fun export(now: Long): String {
        val current = settings.current()
        val novels = db.novelDao().all().groupBy { it.accountId }
        val accounts = db.accountDao().all().map { account ->
            BackupAccount(
                displayName = account.displayName,
                isEnabled = account.isEnabled,
                sortOrder = account.sortOrder,
                forceReloginIntervalDays = account.forceReloginIntervalDays,
                novels = novels[account.id].orEmpty().map { novel ->
                    BackupNovel(
                        title = novel.title,
                        novelSlug = novel.novelSlug,
                        lastVisitedChapterUrl = novel.lastVisitedChapterUrl,
                        lastVisitedChapterNumber = novel.lastVisitedChapterNumber,
                        lastVisitedChapterTitle = novel.lastVisitedChapterTitle,
                        chaptersToUnlockPerRun = novel.chaptersToUnlockPerRun,
                        isEnabled = novel.isEnabled,
                    )
                },
            )
        }
        return BackupCodec.encode(
            BackupData(now, accounts, BackupSettings(current.run, current.reminderEnabled, current.fullAutoRun)),
        )
    }

    /**
     * Merges a backup in. Accounts match by name and novels by slug; a match takes the file's chapter
     * position. Nothing is deleted. New accounts arrive switched off with no credentials, and Full
     * Auto-Run is always left off.
     */
    suspend fun import(text: String): ImportSummary {
        val data = BackupCodec.decode(text)
        var accountsAdded = 0
        var novelsAdded = 0
        var novelsUpdated = 0
        db.withTransaction {
            if (db.batchDao().unfinished() != null) {
                throw FormException("Resume or discard the unfinished run before importing.")
            }
            for (incoming in data.accounts) {
                val existing = db.accountDao().all()
                    .firstOrNull { it.displayName.equals(incoming.displayName, ignoreCase = true) }
                val accountId = existing?.id ?: db.accountDao().insert(
                    AccountEntity(
                        displayName = incoming.displayName,
                        profileName = profiles.newProfileName(),
                        encryptedEmail = null,
                        encryptedPassword = null,
                        encryptionIv = null,
                        forceReloginIntervalDays = incoming.forceReloginIntervalDays,
                        isEnabled = false,
                        sortOrder = db.accountDao().nextSortOrder(),
                    ),
                ).also { accountsAdded++ }

                for (novel in incoming.novels) {
                    val old = db.novelDao().all().firstOrNull {
                        it.accountId == accountId && it.novelSlug.equals(novel.novelSlug, ignoreCase = true)
                    }
                    if (old == null) {
                        db.novelDao().insert(
                            NovelEntity(
                                accountId = accountId,
                                title = novel.title,
                                novelSlug = novel.novelSlug,
                                lastVisitedChapterUrl = novel.lastVisitedChapterUrl,
                                lastVisitedChapterNumber = novel.lastVisitedChapterNumber,
                                lastVisitedChapterTitle = novel.lastVisitedChapterTitle,
                                chaptersToUnlockPerRun = novel.chaptersToUnlockPerRun,
                                isEnabled = novel.isEnabled,
                            ),
                        )
                        novelsAdded++
                    } else {
                        db.novelDao().update(
                            old.copy(
                                title = novel.title,
                                lastVisitedChapterUrl = novel.lastVisitedChapterUrl,
                                lastVisitedChapterNumber = novel.lastVisitedChapterNumber,
                                lastVisitedChapterTitle = novel.lastVisitedChapterTitle,
                                chaptersToUnlockPerRun = novel.chaptersToUnlockPerRun,
                                isEnabled = novel.isEnabled,
                            ),
                        )
                        novelsUpdated++
                    }
                }
            }
        }
        data.settings?.let {
            settings.setRunSettings(it.run)
            settings.setReminderEnabled(it.reminderEnabled)
            settings.setFullAutoRun(false)
        }
        return ImportSummary(accountsAdded, novelsAdded, novelsUpdated)
    }
}
