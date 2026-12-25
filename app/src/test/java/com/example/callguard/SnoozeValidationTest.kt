package com.example.callguard

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SnoozeValidationTest {

    private fun waitingSession() = CallSession(
        sessionId = "sess-1",
        callId = "call-1",
        startedAt = 1_000L,
        nextCheckAt = 61_000L,
        confirmationDeadline = 91_000L,
        snoozeCount = 0,
        protectionEnabled = true,
        terminationReason = null,
        state = SessionState.WAITING_FOR_CONFIRMATION,
        confirmationId = "conf-1",
        confirmationProcessed = false,
    )

    @Test
    fun validConfirmationIsAccepted() {
        val (result, updated) = validateAndSnooze(
            entryState = Call.STATE_ACTIVE,
            session = waitingSession(),
            requestedSessionId = "sess-1",
            requestedConfirmationId = "conf-1",
            nowElapsedMs = 70_000L,
            snoozeDurationSeconds = 60L,
        )
        assertEquals(SnoozeResult.ACCEPTED, result)
        assertEquals(SessionState.SNOOZED, updated.state)
        assertEquals(1, updated.snoozeCount)
        assertEquals(130_000L, updated.nextCheckAt)
        assertNull(updated.confirmationId)
        assertNull(updated.confirmationDeadline)
        assertTrue(updated.confirmationProcessed)
    }

    @Test
    fun mismatchedSessionIdIsRejected() {
        val (result, _) = validateAndSnooze(
            entryState = Call.STATE_ACTIVE,
            session = waitingSession(),
            requestedSessionId = "sess-OLD",
            requestedConfirmationId = "conf-1",
            nowElapsedMs = 70_000L,
            snoozeDurationSeconds = 60L,
        )
        assertEquals(SnoozeResult.SESSION_MISMATCH, result)
    }

    @Test
    fun mismatchedConfirmationIdIsRejected() {
        val (result, _) = validateAndSnooze(
            entryState = Call.STATE_ACTIVE,
            session = waitingSession(),
            requestedSessionId = "sess-1",
            requestedConfirmationId = "conf-STALE",
            nowElapsedMs = 70_000L,
            snoozeDurationSeconds = 60L,
        )
        assertEquals(SnoozeResult.CONFIRMATION_MISMATCH, result)
    }

    @Test
    fun nonActiveCallIsRejected() {
        val (result, _) = validateAndSnooze(
            entryState = Call.STATE_HOLDING,
            session = waitingSession(),
            requestedSessionId = "sess-1",
            requestedConfirmationId = "conf-1",
            nowElapsedMs = 70_000L,
            snoozeDurationSeconds = 60L,
        )
        assertEquals(SnoozeResult.CALL_NOT_ACTIVE, result)
    }

    @Test
    fun expiredDeadlineIsRejected() {
        val (result, _) = validateAndSnooze(
            entryState = Call.STATE_ACTIVE,
            session = waitingSession(),
            requestedSessionId = "sess-1",
            requestedConfirmationId = "conf-1",
            nowElapsedMs = 91_000L,
            snoozeDurationSeconds = 60L,
        )
        assertEquals(SnoozeResult.DEADLINE_EXPIRED, result)
    }

    @Test
    fun alreadyProcessedConfirmationIsRejected() {
        val processed = waitingSession().copy(confirmationProcessed = true)
        val (result, _) = validateAndSnooze(
            entryState = Call.STATE_ACTIVE,
            session = processed,
            requestedSessionId = "sess-1",
            requestedConfirmationId = "conf-1",
            nowElapsedMs = 70_000L,
            snoozeDurationSeconds = 60L,
        )
        assertEquals(SnoozeResult.ALREADY_PROCESSED, result)
    }

    @Test
    fun nonWaitingStateIsRejected() {
        val active = waitingSession().copy(state = SessionState.ACTIVE)
        val (result, _) = validateAndSnooze(
            entryState = Call.STATE_ACTIVE,
            session = active,
            requestedSessionId = "sess-1",
            requestedConfirmationId = "conf-1",
            nowElapsedMs = 70_000L,
            snoozeDurationSeconds = 60L,
        )
        assertEquals(SnoozeResult.NOT_WAITING_FOR_CONFIRMATION, result)
    }
}
