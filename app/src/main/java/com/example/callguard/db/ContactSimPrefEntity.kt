package com.example.callguard.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Stores per-contact preferred SIM account identity (full ComponentName + id).
 */
@Entity(tableName = "contact_sim_prefs")
data class ContactSimPrefEntity(
    @PrimaryKey
    @ColumnInfo(name = "normalized_number")
    val normalizedNumber: String,
    @ColumnInfo(name = "account_component")
    val accountComponent: String,
    @ColumnInfo(name = "account_id")
    val accountId: String,
    @ColumnInfo(name = "account_label")
    val accountLabel: String?,
)
