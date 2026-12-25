package com.example.callguard.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Opt-in Automatic Call Ending entry (one row per normalized phone number).
 * Existing exclusion entries are NEVER converted into this table.
 */
@Entity(tableName = "auto_end_contacts")
data class AutoEndContactEntity(
    @PrimaryKey
    @ColumnInfo(name = "normalized_number")
    val normalizedNumber: String,
    @ColumnInfo(name = "display_number")
    val displayNumber: String,
    @ColumnInfo(name = "contact_lookup_key")
    val contactLookupKey: String?,
    @ColumnInfo(name = "added_at")
    val addedAt: Long,
)
