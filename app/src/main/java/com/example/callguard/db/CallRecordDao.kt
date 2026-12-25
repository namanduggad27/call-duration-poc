package com.example.callguard.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CallRecordDao {
    @Query("SELECT * FROM call_records ORDER BY start_timestamp DESC")
    fun observeAll(): Flow<List<CallRecordEntity>>

    @Query("SELECT * FROM call_records WHERE call_type = :type ORDER BY start_timestamp DESC")
    fun observeByType(type: String): Flow<List<CallRecordEntity>>

    @Query("SELECT * FROM call_records WHERE normalized_number = :normalized ORDER BY start_timestamp DESC")
    fun observeByNormalizedNumber(normalized: String): Flow<List<CallRecordEntity>>

    @Query("SELECT * FROM call_records ORDER BY start_timestamp DESC")
    suspend fun getAll(): List<CallRecordEntity>

    @Query("SELECT * FROM call_records WHERE normalized_number = ''")
    suspend fun getMissingNormalized(): List<CallRecordEntity>

    @Query("SELECT * FROM call_records WHERE start_timestamp BETWEEN :minTime AND :maxTime")
    suspend fun getInTimeWindow(minTime: Long, maxTime: Long): List<CallRecordEntity>

    @Query("SELECT * FROM call_records WHERE system_call_log_id = :sysId LIMIT 1")
    suspend fun findBySystemCallLogId(sysId: String): CallRecordEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: CallRecordEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(records: List<CallRecordEntity>)

    @Query("DELETE FROM call_records WHERE call_id = :callId")
    suspend fun deleteById(callId: String)

    @Query("DELETE FROM call_records")
    suspend fun clearAll()

    // Suppression table (prevents locally deleted records from reappearing on CallLog sync)
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun suppressRecord(entity: SuppressedRecordEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM suppressed_records WHERE record_key = :key)")
    suspend fun isSuppressed(key: String): Boolean

    @Query("SELECT record_key FROM suppressed_records")
    suspend fun getAllSuppressedKeys(): List<String>

    // Per-contact SIM preferences
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSimPref(pref: ContactSimPrefEntity)

    @Query("SELECT * FROM contact_sim_prefs WHERE normalized_number = :normalized LIMIT 1")
    suspend fun getSimPref(normalized: String): ContactSimPrefEntity?

    @Query("DELETE FROM contact_sim_prefs WHERE normalized_number = :normalized")
    suspend fun deleteSimPref(normalized: String)

    @Query("DELETE FROM contact_sim_prefs")
    suspend fun clearSimPrefs()
}
