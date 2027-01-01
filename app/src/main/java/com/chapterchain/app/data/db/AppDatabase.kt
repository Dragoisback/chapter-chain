package com.chapterchain.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        AccountEntity::class,
        NovelEntity::class,
        RunBatchEntity::class,
        RunQueueItemEntity::class,
        ErrorLogEntity::class,
        RunLogEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun novelDao(): NovelDao
    abstract fun batchDao(): BatchDao
    abstract fun logDao(): LogDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "chapterchain.db").build()
    }
}
