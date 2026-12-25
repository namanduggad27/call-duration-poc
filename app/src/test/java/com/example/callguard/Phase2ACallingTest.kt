package com.example.callguard

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2ACallingTest {

    private val sim1 = AccountIdentity("com.android.phone/Telecom", "sim_1")
    private val sim2 = AccountIdentity("com.android.phone/Telecom", "sim_2")
    private val otherProviderSameId = AccountIdentity("com.carrier.voip/Telecom", "sim_1")

    @Test
    fun accountIdentityDistinguishesComponentAndId() {
        val serialized = sim1.serialize()
        val parsed = AccountIdentity.deserialize(serialized)
        assertEquals(sim1, parsed)
        assertTrue(sim1 != otherProviderSameId)
    }

    @Test
    fun simPriorityFollowsExactFiveStepOrder() {
        val available = setOf(sim1, sim2)

        // 1. Manual wins over everything
        assertEquals(
            sim2,
            resolveSimIdentity(sim2, sim1, SimSelectionMode.SPECIFIC, sim1, sim1, available),
        )
        // 2. Remembered contact wins over app default & device default
        assertEquals(
            sim2,
            resolveSimIdentity(null, sim2, SimSelectionMode.SPECIFIC, sim1, sim1, available),
        )
        // 3. App default wins over device default
        assertEquals(
            sim2,
            resolveSimIdentity(null, null, SimSelectionMode.SPECIFIC, sim2, sim1, available),
        )
        // 4. Device default used only when mode is DEVICE_DEFAULT
        assertEquals(
            sim1,
            resolveSimIdentity(null, null, SimSelectionMode.DEVICE_DEFAULT, null, sim1, available),
        )
        assertNull(
            resolveSimIdentity(null, null, SimSelectionMode.ALWAYS_ASK, null, sim1, available),
        )
    }

    @Test
    fun removedSimFallsBackCleanly() {
        // Remembered sim2 was removed; only sim1 remains; app default is sim1.
        assertEquals(
            sim1,
            resolveSimIdentity(null, sim2, SimSelectionMode.SPECIFIC, sim1, null, setOf(sim1)),
        )
        // All preferred SIMs removed -> asks user.
        assertNull(
            resolveSimIdentity(null, sim2, SimSelectionMode.SPECIFIC, sim2, null, setOf(sim1)),
        )
    }

    @Test
    fun callPlacementDebouncePreventsRapidDoubleTap() {
        assertTrue(canStartPlacement(inFlight = false, nowElapsedMs = 2_000L, lastAttemptElapsedMs = 0L, cooldownMs = 1_500L))
        assertFalse(canStartPlacement(inFlight = true, nowElapsedMs = 2_500L, lastAttemptElapsedMs = 2_000L, cooldownMs = 1_500L))
        assertFalse(canStartPlacement(inFlight = false, nowElapsedMs = 2_500L, lastAttemptElapsedMs = 2_000L, cooldownMs = 1_500L))
        assertTrue(canStartPlacement(inFlight = false, nowElapsedMs = 3_600L, lastAttemptElapsedMs = 2_000L, cooldownMs = 1_500L))
    }

    @Test
    fun fourDistinctNotificationChannelsDefined() {
        val channels = setOf(
            POCInCallService.CHANNEL_INCOMING,
            POCInCallService.CHANNEL_ONGOING,
            POCInCallService.CHANNEL_MISSED,
            POCInCallService.CHANNEL_PRESENCE,
        )
        assertEquals(4, channels.size)
        assertTrue(channels.contains("calls_presence"))
    }

    @Test
    fun formatsOutgoingAndEndedConnectionStatesClearly() {
        assertEquals("Choose SIM…", formatCallStateLabel(Call.STATE_SELECT_PHONE_ACCOUNT))
        assertEquals("Connecting…", formatCallStateLabel(Call.STATE_CONNECTING))
        assertEquals("Dialing…", formatCallStateLabel(Call.STATE_DIALING))
        assertEquals("On hold (Timer paused)", formatCallStateLabel(Call.STATE_HOLDING))
        assertEquals("Ending call…", formatCallStateLabel(Call.STATE_DISCONNECTING))
        assertEquals("Auto-ended", formatCallStateLabel(Call.STATE_DISCONNECTED, TerminationReason.PRESENCE_TIMEOUT))
        assertEquals("Call failed", formatCallStateLabel(Call.STATE_DISCONNECTED, TerminationReason.CONNECTION_FAILED))
        assertEquals("Call ended", formatCallStateLabel(Call.STATE_DISCONNECTED, TerminationReason.REMOTE_ENDED))
    }
}
