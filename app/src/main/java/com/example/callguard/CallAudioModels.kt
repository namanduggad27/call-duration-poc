package com.example.callguard

import android.telecom.Call

enum class AudioOutputKind {
    EARPIECE,
    SPEAKER,
    WIRED_HEADSET,
    BLUETOOTH,
}

/** Unified audio output option backed by CallAudioState (API 29-33) or CallEndpoint (API 34+). */
data class AudioOption(
    val id: String,
    val label: String,
    val kind: AudioOutputKind,
    val isActive: Boolean,
    val bluetoothAddress: String? = null,
)

data class AudioRoutingState(
    val isMuted: Boolean = false,
    val options: List<AudioOption> = emptyList(),
) {
    val activeOption: AudioOption?
        get() = options.firstOrNull { it.isActive }

    val isSpeakerOn: Boolean
        get() = activeOption?.kind == AudioOutputKind.SPEAKER

    val hasMultipleOutputs: Boolean
        get() = options.size > 2 || options.any {
            it.kind == AudioOutputKind.BLUETOOTH || it.kind == AudioOutputKind.WIRED_HEADSET
        }
}

/** Pure validation for Quick SMS reply when declining an incoming call. */
fun canQuickReplyViaText(
    callState: Int,
    hasRespondViaTextCapability: Boolean,
    phoneNumber: String?,
): Boolean {
    if (callState != Call.STATE_RINGING) return false
    if (!hasRespondViaTextCapability) return false
    return !phoneNumber.isNullOrBlank() && phoneNumber != "Unknown"
}

/** Pure guard checking whether the app should allow "Add Call". */
fun canOfferAddCall(
    telecomCanAddCall: Boolean,
    activeCallState: Int,
    hasHoldCapability: Boolean,
    totalCallCount: Int,
    isEmergencyCall: Boolean,
    hasPendingPlacement: Boolean,
): Boolean {
    if (!telecomCanAddCall) return false
    if (hasPendingPlacement) return false
    if (isEmergencyCall) return false
    if (totalCallCount >= 2) return false
    return activeCallState == Call.STATE_HOLDING || (activeCallState == Call.STATE_ACTIVE && hasHoldCapability)
}
