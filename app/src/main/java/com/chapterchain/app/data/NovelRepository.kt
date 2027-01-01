package com.chapterchain.app.data

import com.chapterchain.app.data.backup.BackupCodec
import com.chapterchain.app.data.db.AppDatabase
import com.chapterchain.app.data.db.NovelEntity
import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.domain.Novel
import com.chapterchain.app.domain.NovelStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Blank [title] or [chapterNumber] mean "work it out from the link". */
data class NovelForm(
    val accountId: Long,
    val chapterUrl: String,
    val title: String,
    val chapterNumber: String,
    val chaptersPerRun: Int,
    val isEnabled: Boolean,
)

class NovelRepository(private val db: AppDatabase) {
    private val dao get() = db.novelDao()

    fun observe(): Flow<List<Novel>> = dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    /** Creates the novel when [id] is null. Nothing is loaded from the site, so nothing is spent. */
    suspend fun save(id: Long?, form: NovelForm): Long {
        val ref = ChapterUrls.parse(form.chapterUrl)
            ?: throw FormException("Paste a chapter link like https://www.wuxiaworld.com/novel/<novel>/<chapter>.")
        if (form.chaptersPerRun !in 1..BackupCodec.MAX_CHAPTERS_PER_RUN) {
            throw FormException("Chapters per run must be 1 to ${BackupCodec.MAX_CHAPTERS_PER_RUN}.")
        }
        db.accountDao().byId(form.accountId) ?: throw FormException("Choose an account.")
        val numberText = form.chapterNumber.trim()
        val number = if (numberText.isEmpty()) {
            ChapterUrls.chapterNumber(ref.chapterSlug)
        } else {
            numberText.toIntOrNull()?.takeIf { it >= 0 }
                ?: throw FormException("Chapter number must be a whole number.")
        }
        val title = form.title.trim().ifEmpty { ChapterUrls.titleFromSlug(ref.novelSlug) }
        val duplicate = dao.all().any {
            it.id != id && it.accountId == form.accountId && it.novelSlug.equals(ref.novelSlug, ignoreCase = true)
        }
        if (duplicate) throw FormException("This account already tracks that novel.")
        val chapterTitle = number?.let { "Chapter $it" } ?: ChapterUrls.titleFromSlug(ref.chapterSlug)

        if (id == null) {
            return dao.insert(
                NovelEntity(
                    accountId = form.accountId,
                    title = title,
                    novelSlug = ref.novelSlug,
                    lastVisitedChapterUrl = ref.url,
                    lastVisitedChapterNumber = number,
                    lastVisitedChapterTitle = chapterTitle,
                    chaptersToUnlockPerRun = form.chaptersPerRun,
                    isEnabled = form.isEnabled,
                ),
            )
        }
        val old = dao.byId(id) ?: throw FormException("This novel no longer exists.")
        val moved = !ChapterUrls.isSameChapter(old.lastVisitedChapterUrl, ref.url)
        val renumbered = number != old.lastVisitedChapterNumber
        dao.update(
            old.copy(
                accountId = form.accountId,
                title = title,
                novelSlug = ref.novelSlug,
                lastVisitedChapterUrl = ref.url,
                lastVisitedChapterNumber = number,
                lastVisitedChapterTitle = if (moved || renumbered) chapterTitle else old.lastVisitedChapterTitle,
                chaptersToUnlockPerRun = form.chaptersPerRun,
                isEnabled = form.isEnabled,
                status = if (moved) NovelStatus.IDLE else old.status,
            ),
        )
        return id
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) = dao.setEnabled(id, enabled)

    suspend fun delete(id: Long) = dao.delete(id)
}
