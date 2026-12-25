package com.example.callguard

import java.util.UUID

/** Explicit reason describing how/why a call terminated. */
enum class TerminationReason {
    USER_ENDED,
    REMOTE_ENDED,
    PRESENCE_TIMEOUT,
    REJECTED,
    MISSED,
    CONNECTION_FAILED,
    UNKNOWN,
}

/** Explicit call classification for call history and UI rendering. */
enum class CallType {
    INCOMING,
    OUTGOING,
    MISSED,
    REJECTED,
    UNKNOWN,
}

/**
 * Historical record of a cellular call persisted in Room.
 */
data class CallRecord(
    val callId: String = UUID.randomUUID().toString(),
    val phoneNumber: String,
    val callType: CallType = CallType.UNKNOWN,
    val startTimestamp: Long = System.currentTimeMillis(),
    val connectedTimestamp: Long? = null,
    val endTimestamp: Long = System.currentTimeMillis(),
    val durationSeconds: Long = 0L,
    val terminationReason: TerminationReason = TerminationReason.UNKNOWN,
    val simAccount: String? = null,
    val snoozeCount: Int = 0,
    val protectionEnabled: Boolean = true,
    val normalizedNumber: String = PiiMasker.normalizeDigits(phoneNumber),
    val systemCallLogId: String? = null,
) {
    val autoDisconnected: Boolean
        get() = terminationReason == TerminationReason.PRESENCE_TIMEOUT
}
