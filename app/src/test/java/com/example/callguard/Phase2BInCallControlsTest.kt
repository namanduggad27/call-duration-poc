package com.example.callguard

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2BInCallControlsTest {

    @Test
    fun audioRoutingDetectsSpeakerAndMultipleOutputs() {
        val earpieceOnly = AudioRoutingState(
            isMuted = false,
            options = listOf(
                AudioOption("e", "Earpiece", AudioOutputKind.EARPIECE, isActive = true),
                AudioOption("s", "Speaker", AudioOutputKind.SPEAKER, isActive = false),
            ),
        )
        assertFalse(earpieceOnly.isSpeakerOn)
        assertFalse(earpieceOnly.hasMultipleOutputs)

        val withBluetooth = AudioRoutingState(
            isMuted = true,
            options = listOf(
                AudioOption("e", "Earpiece", AudioOutputKind.EARPIECE, isActive = false),
                AudioOption("s", "Speaker", AudioOutputKind.SPEAKER, isActive = false),
                AudioOption("bt", "AirPods", AudioOutputKind.BLUETOOTH, isActive = true, bluetoothAddress = "AA:BB"),
            ),
        )
        assertTrue(withBluetooth.isMuted)
        assertTrue(withBluetooth.hasMultipleOutputs)
        assertEquals(AudioOutputKind.BLUETOOTH, withBluetooth.activeOption?.kind)
    }

    @Test
    fun quickReplyRequiresRingingCapabilityAndValidNumber() {
        assertTrue(canQuickReplyViaText(Call.STATE_RINGING, true, "+919876543210"))
        assertFalse(canQuickReplyViaText(Call.STATE_ACTIVE, true, "+919876543210"))
        assertFalse(canQuickReplyViaText(Call.STATE_RINGING, false, "+919876543210"))
        assertFalse(canQuickReplyViaText(Call.STATE_RINGING, true, ""))
        assertFalse(canQuickReplyViaText(Call.STATE_RINGING, true, "Unknown"))
    }

    @Test
    fun addCallChecksAllSafetyGuards() {
        assertTrue(
            canOfferAddCall(
                telecomCanAddCall = true,
                activeCallState = Call.STATE_ACTIVE,
                hasHoldCapability = true,
                totalCallCount = 1,
                isEmergencyCall = false,
                hasPendingPlacement = false,
            ),
        )
        // Denied by Telecom
        assertFalse(canOfferAddCall(false, Call.STATE_ACTIVE, true, 1, false, false))
        // Denied when active call cannot hold
        assertFalse(canOfferAddCall(true, Call.STATE_ACTIVE, false, 1, false, false))
        // Denied on emergency call
        assertFalse(canOfferAddCall(true, Call.STATE_ACTIVE, true, 1, true, false))
        // Denied when placement already pending
        assertFalse(canOfferAddCall(true, Call.STATE_ACTIVE, true, 1, false, true))
        // Denied when already 2 calls present
        assertFalse(canOfferAddCall(true, Call.STATE_ACTIVE, true, 2, false, false))
        // Allowed if single call is already held
        assertTrue(canOfferAddCall(true, Call.STATE_HOLDING, false, 1, false, false))
    }
}
