package com.example.callguard.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Tracks locally deleted record identities so they do NOT reappear during system CallLog sync.
 * Deleting a record in CallGuard never modifies Android's system call log.
 */
@Entity(tableName = "suppressed_records")
data class SuppressedRecordEntity(
    @PrimaryKey
    @ColumnInfo(name = "record_key")
    val recordKey: String,
    @ColumnInfo(name = "suppressed_at")
    val suppressedAt: Long,
)
