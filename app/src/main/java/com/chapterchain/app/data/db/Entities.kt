package com.chapterchain.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.chapterchain.app.domain.Account
import com.chapterchain.app.domain.BatchStatus
import com.chapterchain.app.domain.LogLevel
import com.chapterchain.app.domain.Novel
import com.chapterchain.app.domain.NovelStatus
import com.chapterchain.app.domain.QueueItem
import com.chapterchain.app.domain.QueueStatus
import com.chapterchain.app.domain.RunBatch
import com.chapterchain.app.domain.RunTrigger

@Entity(tableName = "accounts", indices = [Index(value = ["profileName"], unique = true)])
data class AccountEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val displayName: String,
    val profileName: String,
    /** AES-256-GCM ciphertext. Null for an account imported from a backup. */
    val encryptedEmail: ByteArray?,
    val encryptedPassword: ByteArray?,
    /** Two 12-byte IVs: the email's followed by the password's. */
    val encryptionIv: ByteArray?,
    val lastForceLoginAt: Long? = null,
    val lastDailyCheckInAt: Long? = null,
    val forceReloginIntervalDays: Int? = null,
    val isEnabled: Boolean = true,
    val sortOrder: Int = 0,
) {
    val hasCredentials: Boolean
        get() = encryptedEmail != null && encryptedPassword != null && encryptionIv != null

    fun toDomain() = Account(
        id = id,
        displayName = displayName,
        profileName = profileName,
        lastForceLoginAt = lastForceLoginAt,
        lastDailyCheckInAt = lastDailyCheckInAt,
        forceReloginIntervalDays = forceReloginIntervalDays,
        isEnabled = isEnabled,
        sortOrder = sortOrder,
        hasCredentials = hasCredentials,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AccountEntity) return false
        return id == other.id &&
            displayName == other.displayName &&
            profileName == other.profileName &&
            encryptedEmail.contentEquals(other.encryptedEmail) &&
            encryptedPassword.contentEquals(other.encryptedPassword) &&
            encryptionIv.contentEquals(other.encryptionIv) &&
            lastForceLoginAt == other.lastForceLoginAt &&
            lastDailyCheckInAt == other.lastDailyCheckInAt &&
            forceReloginIntervalDays == other.forceReloginIntervalDays &&
            isEnabled == other.isEnabled &&
            sortOrder == other.sortOrder
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + profileName.hashCode()
        result = 31 * result + (encryptedEmail?.contentHashCode() ?: 0)
        result = 31 * result + (encryptedPassword?.contentHashCode() ?: 0)
        result = 31 * result + (encryptionIv?.contentHashCode() ?: 0)
        result = 31 * result + (lastForceLoginAt?.hashCode() ?: 0)
        result = 31 * result + (lastDailyCheckInAt?.hashCode() ?: 0)
        result = 31 * result + (forceReloginIntervalDays ?: 0)
        result = 31 * result + isEnabled.hashCode()
        result = 31 * result + sortOrder
        return result
    }
}

@Entity(
    tableName = "novels",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("accountId")],
)
data class NovelEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val title: String,
    val novelSlug: String,
    val lastVisitedChapterUrl: String,
    val lastVisitedChapterNumber: Int?,
    val lastVisitedChapterTitle: String?,
    val chaptersToUnlockPerRun: Int,
    val isEnabled: Boolean = true,
    val status: NovelStatus = NovelStatus.IDLE,
    val lastRunTimestamp: Long? = null,
) {
    fun toDomain() = Novel(
        id = id,
        accountId = accountId,
        title = title,
        novelSlug = novelSlug,
        lastVisitedChapterUrl = lastVisitedChapterUrl,
        lastVisitedChapterNumber = lastVisitedChapterNumber,
        lastVisitedChapterTitle = lastVisitedChapterTitle,
        chaptersToUnlockPerRun = chaptersToUnlockPerRun,
        isEnabled = isEnabled,
        status = status,
        lastRunTimestamp = lastRunTimestamp,
    )
}

@Entity(tableName = "run_batches")
data class RunBatchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trigger: RunTrigger,
    val status: BatchStatus,
    val createdAt: Long,
    val finishedAt: Long? = null,
    val errorLogId: Long? = null,
    /** How often the scheduler has picked this run up again on its own. */
    val autoResumeCount: Int = 0,
) {
    fun toDomain() = RunBatch(id, trigger, status, createdAt, finishedAt, errorLogId)
}

@Entity(
    tableName = "run_queue_items",
    foreignKeys = [
        ForeignKey(
            entity = RunBatchEntity::class,
            parentColumns = ["id"],
            childColumns = ["batchId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("batchId")],
)
data class RunQueueItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val batchId: Long,
    val accountId: Long,
    val novelId: Long,
    val position: Int,
    val targetChapters: Int,
    val completedChapters: Int = 0,
    val status: QueueStatus = QueueStatus.PENDING,
    val errorLogId: Long? = null,
) {
    fun toDomain() = QueueItem(
        id, batchId, accountId, novelId, position, targetChapters, completedChapters, status, errorLogId,
    )
}

@Entity(tableName = "error_logs")
data class ErrorLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val category: String,
    val title: String,
    val message: String,
    val accountId: Long?,
    val accountName: String?,
    val novelId: Long?,
    val novelTitle: String?,
    val batchId: Long?,
    val currentUrl: String?,
    val targetUrl: String?,
    val completedChapters: Int?,
    val targetChapters: Int?,
    /** The full text that "Copy Log" copies. Already redacted. */
    val report: String,
)

@Entity(tableName = "run_logs")
data class RunLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val level: LogLevel,
    val message: String,
    val accountId: Long?,
    val novelId: Long?,
    val batchId: Long?,
)
