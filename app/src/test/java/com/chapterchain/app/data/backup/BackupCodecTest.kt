package com.chapterchain.app.data.backup

import com.chapterchain.app.domain.DelayRange
import com.chapterchain.app.domain.RunSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupCodecTest {
    private val novel = BackupNovel(
        title = "Coiling Dragon",
        novelSlug = "coiling-dragon",
        lastVisitedChapterUrl = "https://www.wuxiaworld.com/novel/coiling-dragon/cd-chapter-3",
        lastVisitedChapterNumber = 3,
        lastVisitedChapterTitle = "Chapter 3",
        chaptersToUnlockPerRun = 2,
        isEnabled = false,
    )
    private val data = BackupData(
        exportedAt = 42,
        accounts = listOf(BackupAccount("Main", true, 0, 5, listOf(novel))),
        settings = BackupSettings(RunSettings(interDelay = DelayRange(30, 60)), false, true),
    )

    @Test
    fun roundTrips() {
        assertEquals(data, BackupCodec.decode(BackupCodec.encode(data)))
    }

    @Test
    fun containsNoCredentialOrCookieFields() {
        val text = BackupCodec.encode(data).lowercase()
        listOf("password", "email", "cookie", "token", "profilename", "encrypt").forEach {
            assertFalse(it, it in text)
        }
    }

    @Test
    fun clampsUnsafeValuesFromAnEditedFile() {
        val text = BackupCodec.encode(data)
            .replace("\"chaptersToUnlockPerRun\": 2", "\"chaptersToUnlockPerRun\": 100000")
            .replace("\"interDelayMaxSeconds\": 60", "\"interDelayMaxSeconds\": 9999")
        val read = BackupCodec.decode(text)
        assertEquals(50, read.accounts[0].novels[0].chaptersToUnlockPerRun)
        assertEquals(120, read.settings!!.run.interDelay.maxSeconds)
    }

    @Test
    fun rejectsOtherFilesAndBadLinks() {
        listOf(
            "not json",
            "[1,2]",
            "{}",
            """{"format":"chapterchain-backup","version":99,"accounts":[]}""",
            BackupCodec.encode(data).replace("www.wuxiaworld.com", "evil.example"),
        ).forEach { text ->
            assertThrows(BackupFormatException::class.java) { BackupCodec.decode(text) }
        }
    }
}
