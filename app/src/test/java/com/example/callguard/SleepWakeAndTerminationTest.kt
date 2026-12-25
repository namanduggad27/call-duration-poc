package com.example.callguard

import android.telecom.Call
import android.telecom.DisconnectCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepWakeAndTerminationTest {

    @Test
    fun failsafeSuppressesAutoDisconnectWhenNoAlertSurfaceAvailable() {
        val waiting = CallSession(
            sessionId = "s1",
            callId = "c1",
            startedAt = 0L,
            nextCheckAt = 60_000L,
            confirmationDeadline = 90_000L,
            snoozeCount = 0,
            protectionEnabled = true,
            terminationReason = null,
            state = SessionState.WAITING_FOR_CONFIRMATION,
            confirmationId = "cf1",
        )
        val effect = evaluateSessionTick(
            entryState = Call.STATE_ACTIVE,
            session = waiting,
            nowElapsedMs = 95_000L,
            confirmationWindowSeconds = 30L,
            canPresentAlert = false,
            isExempt = false,
        )
        assertFalse(effect.shouldAutoDisconnect)
        assertTrue(effect.updatedSession.alertSuppressedNoSurface)
    }

    @Test
    fun sleepPastDeadlineGrantsFreshConfirmationWindowInsteadOfInstantKill() {
        val waiting = CallSession(
            sessionId = "s1",
            callId = "c1",
            startedAt = 0L,
            nextCheckAt = 60_000L,
            confirmationDeadline = 90_000L,
            snoozeCount = 0,
            protectionEnabled = true,
            terminationReason = null,
            state = SessionState.WAITING_FOR_CONFIRMATION,
            confirmationId = "old-cf",
        )
        val effect = evaluateSessionTick(
            entryState = Call.STATE_ACTIVE,
            session = waiting,
            nowElapsedMs = 200_000L, // slept way past 90s + 30s
            confirmationWindowSeconds = 30L,
            canPresentAlert = true,
            isExempt = false,
            confirmationIdFactory = { "fresh-cf" },
        )
        assertFalse(effect.shouldAutoDisconnect)
        assertTrue(effect.shouldStartVibration)
        assertEquals("fresh-cf", effect.updatedSession.confirmationId)
        assertEquals(230_000L, effect.updatedSession.confirmationDeadline)
    }

    @Test
    fun normalExpiryTriggersAutoDisconnectWithPresenceTimeoutReason() {
        val waiting = CallSession(
            sessionId = "s1",
            callId = "c1",
            startedAt = 0L,
            nextCheckAt = 60_000L,
            confirmationDeadline = 90_000L,
            snoozeCount = 0,
            protectionEnabled = true,
            terminationReason = null,
            state = SessionState.WAITING_FOR_CONFIRMATION,
            confirmationId = "cf1",
        )
        val effect = evaluateSessionTick(
            entryState = Call.STATE_ACTIVE,
            session = waiting,
            nowElapsedMs = 91_000L,
            confirmationWindowSeconds = 30L,
            canPresentAlert = true,
            isExempt = false,
        )
        assertTrue(effect.shouldAutoDisconnect)
        assertEquals(TerminationReason.PRESENCE_TIMEOUT, effect.updatedSession.pendingTerminationReason)
        assertNotNull(effect.logEvent)
    }

    @Test
    fun exemptCallClearsPendingAlertAndStopsVibration() {
        val waiting = CallSession(
            sessionId = "s1",
            callId = "c1",
            startedAt = 0L,
            nextCheckAt = 60_000L,
            confirmationDeadline = 90_000L,
            snoozeCount = 0,
            protectionEnabled = true,
            terminationReason = null,
            state = SessionState.WAITING_FOR_CONFIRMATION,
            confirmationId = "cf1",
        )
        val effect = evaluateSessionTick(
            entryState = Call.STATE_ACTIVE,
            session = waiting,
            nowElapsedMs = 70_000L,
            confirmationWindowSeconds = 30L,
            canPresentAlert = true,
            isExempt = true,
        )
        assertFalse(effect.shouldAutoDisconnect)
        assertTrue(effect.shouldStopVibration)
        assertEquals(SessionState.ACTIVE, effect.updatedSession.state)
    }

    @Test
    fun pendingPresenceTimeoutIsPreservedAcrossDisconnectedCallback() {
        val reason = resolveFinalTerminationReason(
            pendingReason = TerminationReason.PRESENCE_TIMEOUT,
            telecomDisconnectCode = DisconnectCause.LOCAL,
            direction = Call.Details.DIRECTION_OUTGOING,
            hadBeenActive = true,
        )
        assertEquals(TerminationReason.PRESENCE_TIMEOUT, reason)
    }

    @Test
    fun unknownWhenNoPendingReasonAndUnknownCause() {
        val reason = resolveFinalTerminationReason(
            pendingReason = null,
            telecomDisconnectCode = null,
            direction = Call.Details.DIRECTION_OUTGOING,
            hadBeenActive = true,
        )
        assertEquals(TerminationReason.UNKNOWN, reason)
    }

    @Test
    fun classifiesMissedAndRejectedCallsProperly() {
        assertEquals(
            CallType.MISSED,
            resolveCallType(Call.Details.DIRECTION_INCOMING, TerminationReason.MISSED, hadBeenActive = false),
        )
        assertEquals(
            CallType.REJECTED,
            resolveCallType(Call.Details.DIRECTION_INCOMING, TerminationReason.REJECTED, hadBeenActive = false),
        )
        assertEquals(
            CallType.INCOMING,
            resolveCallType(Call.Details.DIRECTION_INCOMING, TerminationReason.REMOTE_ENDED, hadBeenActive = true),
        )
        assertEquals(
            CallType.OUTGOING,
            resolveCallType(Call.Details.DIRECTION_OUTGOING, TerminationReason.USER_ENDED, hadBeenActive = true),
        )
    }
}
