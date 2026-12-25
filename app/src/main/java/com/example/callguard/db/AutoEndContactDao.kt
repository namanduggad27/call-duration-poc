package com.example.callguard.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AutoEndContactDao {
    @Query("SELECT * FROM auto_end_contacts ORDER BY added_at DESC")
    fun observeAll(): Flow<List<AutoEndContactEntity>>

    @Query("SELECT normalized_number FROM auto_end_contacts")
    suspend fun getAllNormalized(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AutoEndContactEntity)

    @Query("DELETE FROM auto_end_contacts WHERE normalized_number = :normalizedNumber")
    suspend fun deleteByNormalizedNumber(normalizedNumber: String)

    @Query("DELETE FROM auto_end_contacts")
    suspend fun clearAll()
}
