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

    @Query("SELECT * FROM call_records ORDER BY start_timestamp DESC")
    suspend fun getAll(): List<CallRecordEntity>

    @Query(
        "SELECT * FROM call_records " +
            "WHERE start_timestamp BETWEEN :minTime AND :maxTime",
    )
    suspend fun getInTimeWindow(minTime: Long, maxTime: Long): List<CallRecordEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: CallRecordEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(records: List<CallRecordEntity>)

    @Query("DELETE FROM call_records")
    suspend fun clearAll()
}
