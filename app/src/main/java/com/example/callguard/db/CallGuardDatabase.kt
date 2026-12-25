package com.example.callguard.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        CallRecordEntity::class,
        SuppressedRecordEntity::class,
        ContactSimPrefEntity::class,
        AutoEndContactEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class CallGuardDatabase : RoomDatabase() {
    abstract fun callRecordDao(): CallRecordDao
    abstract fun autoEndContactDao(): AutoEndContactDao

    companion object {
        private const val DB_NAME = "callguard.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE call_records ADD COLUMN normalized_number TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "ALTER TABLE call_records ADD COLUMN system_call_log_id TEXT",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_call_records_normalized_number " +
                        "ON call_records(normalized_number)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_call_records_system_call_log_id " +
                        "ON call_records(system_call_log_id)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS suppressed_records (" +
                        "record_key TEXT NOT NULL PRIMARY KEY, " +
                        "suppressed_at INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS contact_sim_prefs (" +
                        "normalized_number TEXT NOT NULL PRIMARY KEY, " +
                        "account_component TEXT NOT NULL, " +
                        "account_id TEXT NOT NULL, " +
                        "account_label TEXT)",
                )
            }
        }

        /**
         * Adds opt-in auto_end_contacts table (starts EMPTY; old exclusions are NOT migrated).
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS auto_end_contacts (" +
                        "normalized_number TEXT NOT NULL PRIMARY KEY, " +
                        "display_number TEXT NOT NULL, " +
                        "contact_lookup_key TEXT, " +
                        "added_at INTEGER NOT NULL)",
                )
            }
        }

        @Volatile
        private var instance: CallGuardDatabase? = null

        fun getInstance(context: Context): CallGuardDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    CallGuardDatabase::class.java,
                    DB_NAME,
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
