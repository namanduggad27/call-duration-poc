package com.example.callguard.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.callguard.CallRecord
import com.example.callguard.CallType
import com.example.callguard.PiiMasker
import com.example.callguard.TerminationReason

@Entity(
    tableName = "call_records",
    indices = [
        Index(value = ["start_timestamp"]),
        Index(value = ["phone_number"]),
        Index(value = ["normalized_number"]),
        Index(value = ["system_call_log_id"]),
    ],
)
data class CallRecordEntity(
    @PrimaryKey
    @ColumnInfo(name = "call_id")
    val callId: String,
    @ColumnInfo(name = "phone_number")
    val phoneNumber: String,
    @ColumnInfo(name = "call_type")
    val callType: String,
    @ColumnInfo(name = "start_timestamp")
    val startTimestamp: Long,
    @ColumnInfo(name = "connected_timestamp")
    val connectedTimestamp: Long?,
    @ColumnInfo(name = "end_timestamp")
    val endTimestamp: Long,
    @ColumnInfo(name = "duration_seconds")
    val durationSeconds: Long,
    @ColumnInfo(name = "termination_reason")
    val terminationReason: String,
    @ColumnInfo(name = "sim_account")
    val simAccount: String?,
    @ColumnInfo(name = "snooze_count")
    val snoozeCount: Int,
    @ColumnInfo(name = "protection_enabled")
    val protectionEnabled: Boolean,
    @ColumnInfo(name = "normalized_number", defaultValue = "")
    val normalizedNumber: String = "",
    @ColumnInfo(name = "system_call_log_id")
    val systemCallLogId: String? = null,
) {
    fun toDomain(): CallRecord = CallRecord(
        callId = callId,
        phoneNumber = phoneNumber,
        callType = runCatching { CallType.valueOf(callType) }.getOrDefault(CallType.UNKNOWN),
        startTimestamp = startTimestamp,
        connectedTimestamp = connectedTimestamp,
        endTimestamp = endTimestamp,
        durationSeconds = durationSeconds,
        terminationReason = runCatching { TerminationReason.valueOf(terminationReason) }
            .getOrDefault(TerminationReason.UNKNOWN),
        simAccount = simAccount,
        snoozeCount = snoozeCount,
        protectionEnabled = protectionEnabled,
        normalizedNumber = normalizedNumber.ifBlank { PiiMasker.normalizeDigits(phoneNumber) },
        systemCallLogId = systemCallLogId,
    )

    companion object {
        fun fromDomain(record: CallRecord): CallRecordEntity = CallRecordEntity(
            callId = record.callId,
            phoneNumber = record.phoneNumber,
            callType = record.callType.name,
            startTimestamp = record.startTimestamp,
            connectedTimestamp = record.connectedTimestamp,
            endTimestamp = record.endTimestamp,
            durationSeconds = record.durationSeconds,
            terminationReason = record.terminationReason.name,
            simAccount = record.simAccount,
            snoozeCount = record.snoozeCount,
            protectionEnabled = record.protectionEnabled,
            normalizedNumber = record.normalizedNumber.ifBlank { PiiMasker.normalizeDigits(record.phoneNumber) },
            systemCallLogId = record.systemCallLogId,
        )
    }
}
