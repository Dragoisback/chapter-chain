package com.chapterchain.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.chapterchain.app.domain.BatchStatus
import com.chapterchain.app.domain.NovelStatus
import com.chapterchain.app.domain.QueueStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY sortOrder, id")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY sortOrder, id")
    suspend fun all(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun byId(id: Long): AccountEntity?

    @Insert
    suspend fun insert(account: AccountEntity): Long

    @Update
    suspend fun update(account: AccountEntity)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE accounts SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE accounts SET lastForceLoginAt = :at WHERE id = :id")
    suspend fun setLastForceLogin(id: Long, at: Long?)

    @Query("UPDATE accounts SET lastDailyCheckInAt = :at WHERE id = :id")
    suspend fun setLastCheckIn(id: Long, at: Long?)

    @Query("SELECT COALESCE(MAX(sortOrder), -1) + 1 FROM accounts")
    suspend fun nextSortOrder(): Int
}

@Dao
interface NovelDao {
    @Query("SELECT * FROM novels ORDER BY accountId, id")
    fun observeAll(): Flow<List<NovelEntity>>

    @Query("SELECT * FROM novels ORDER BY accountId, id")
    suspend fun all(): List<NovelEntity>

    @Query("SELECT * FROM novels WHERE id = :id")
    suspend fun byId(id: Long): NovelEntity?

    @Insert
    suspend fun insert(novel: NovelEntity): Long

    @Update
    suspend fun update(novel: NovelEntity)

    @Query("DELETE FROM novels WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE novels SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query("UPDATE novels SET status = :status, lastRunTimestamp = :lastRunAt WHERE id = :id")
    suspend fun setStatus(id: Long, status: NovelStatus, lastRunAt: Long)
}

@Dao
interface BatchDao {
    @Insert
    suspend fun insertBatch(batch: RunBatchEntity): Long

    @Insert
    suspend fun insertItems(items: List<RunQueueItemEntity>)

    @Query("SELECT * FROM run_batches WHERE id = :id")
    suspend fun batch(id: Long): RunBatchEntity?

    @Query(
        "SELECT * FROM run_batches WHERE status IN ('RUNNING', 'PAUSED_USER', 'PAUSED_ERROR') " +
            "ORDER BY id DESC LIMIT 1",
    )
    suspend fun unfinished(): RunBatchEntity?

    @Query(
        "SELECT * FROM run_batches WHERE status IN ('RUNNING', 'PAUSED_USER', 'PAUSED_ERROR') " +
            "ORDER BY id DESC LIMIT 1",
    )
    fun observeUnfinished(): Flow<RunBatchEntity?>

    @Query("SELECT * FROM run_queue_items WHERE batchId = :batchId ORDER BY position")
    suspend fun items(batchId: Long): List<RunQueueItemEntity>

    @Query(
        "SELECT * FROM run_queue_items WHERE batchId IN " +
            "(SELECT id FROM run_batches WHERE status IN ('RUNNING', 'PAUSED_USER', 'PAUSED_ERROR')) " +
            "ORDER BY batchId, position",
    )
    fun observeUnfinishedItems(): Flow<List<RunQueueItemEntity>>

    @Query(
        "UPDATE run_batches SET status = :status, errorLogId = :errorLogId, finishedAt = :finishedAt " +
            "WHERE id = :id",
    )
    suspend fun setBatchStatus(id: Long, status: BatchStatus, errorLogId: Long?, finishedAt: Long?)

    @Query("UPDATE run_batches SET autoResumeCount = autoResumeCount + 1 WHERE id = :id")
    suspend fun countAutoResume(id: Long)

    @Query("UPDATE run_queue_items SET status = :status, errorLogId = :errorLogId WHERE id = :id")
    suspend fun setItemStatus(id: Long, status: QueueStatus, errorLogId: Long?)

    @Query("UPDATE run_queue_items SET completedChapters = completedChapters + 1 WHERE id = :id")
    suspend fun countChapter(id: Long)

    @Query(
        "DELETE FROM run_batches WHERE status IN ('COMPLETED', 'DISCARDED') AND id NOT IN " +
            "(SELECT id FROM run_batches ORDER BY id DESC LIMIT :keep)",
    )
    suspend fun trim(keep: Int)
}

@Dao
interface LogDao {
    @Insert
    suspend fun insertError(entry: ErrorLogEntity): Long

    @Insert
    suspend fun insertRun(entry: RunLogEntity): Long

    @Query("SELECT * FROM error_logs ORDER BY id DESC LIMIT :limit")
    fun observeErrors(limit: Int): Flow<List<ErrorLogEntity>>

    @Query("SELECT * FROM run_logs ORDER BY id DESC LIMIT :limit")
    fun observeRunLogs(limit: Int): Flow<List<RunLogEntity>>

    @Query("SELECT * FROM error_logs WHERE id = :id")
    fun observeError(id: Long): Flow<ErrorLogEntity?>

    @Query("SELECT * FROM error_logs WHERE id = :id")
    suspend fun error(id: Long): ErrorLogEntity?

    @Query("SELECT * FROM error_logs ORDER BY id")
    suspend fun allErrors(): List<ErrorLogEntity>

    @Query("SELECT * FROM run_logs ORDER BY id")
    suspend fun allRunLogs(): List<RunLogEntity>

    @Query("DELETE FROM error_logs WHERE id NOT IN (SELECT id FROM error_logs ORDER BY id DESC LIMIT :keep)")
    suspend fun trimErrors(keep: Int)

    @Query("DELETE FROM run_logs WHERE id NOT IN (SELECT id FROM run_logs ORDER BY id DESC LIMIT :keep)")
    suspend fun trimRunLogs(keep: Int)

    @Query("DELETE FROM error_logs")
    suspend fun clearErrors()

    @Query("DELETE FROM run_logs")
    suspend fun clearRunLogs()
}
