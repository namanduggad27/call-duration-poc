package com.example.callguard.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [CallRecordEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class CallGuardDatabase : RoomDatabase() {
    abstract fun callRecordDao(): CallRecordDao

    companion object {
        private const val DB_NAME = "callguard.db"

        @Volatile
        private var instance: CallGuardDatabase? = null

        fun getInstance(context: Context): CallGuardDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    CallGuardDatabase::class.java,
                    DB_NAME,
                ).build().also { instance = it }
            }
        }
    }
}
