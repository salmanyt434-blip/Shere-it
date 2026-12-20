package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [TransferSessionEntity::class, TransferItemEntity::class],
    version = 1,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transferDao(): TransferDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "beamdrop_history.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}

class TransferRepository(private val dao: TransferDao) {
    val sessions = dao.observeAllSessions()

    fun observeSession(sessionId: String) = dao.observeSession(sessionId)

    fun observeItems(sessionId: String) = dao.observeItemsForSession(sessionId)

    suspend fun recordSession(
        session: TransferSessionEntity,
        items: List<TransferItemEntity>
    ) {
        dao.insertSession(session)
        if (items.isNotEmpty()) {
            dao.insertItems(items)
        }
    }

    suspend fun deleteSession(sessionId: String) {
        dao.deleteSession(sessionId)
    }

    suspend fun clearAllHistory() {
        dao.clearAllHistory()
    }
}
