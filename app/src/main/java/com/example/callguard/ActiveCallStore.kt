package com.example.callguard

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.VideoProfile
import android.telephony.PhoneNumberUtils
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How long we wait for Telecom to confirm a requested disconnect before marking failure. */
const val DISCONNECT_TIMEOUT_MS = 5_000L

/** Minimum gap between automated/repeated disconnect requests on the same call. */
const val DISCONNECT_RETRY_COOLDOWN_MS = 5_000L

enum class DisconnectOutcome { PENDING, TELECOM_CONFIRMED, NO_CONFIRMATION }

enum class Verdict { PENDING, PASS, FAIL }

enum class SessionState {
    IDLE,
    RINGING,
    CONNECTING,
    ACTIVE,
    HOLDING,
    WAITING_FOR_CONFIRMATION,
    SNOOZED,
    DISCONNECTING,
    DISCONNECTED,
}

enum class SnoozeResult {
    ACCEPTED,
    CALL_NOT_FOUND,
    SESSION_MISMATCH,
    CONFIRMATION_MISMATCH,
    ALREADY_PROCESSED,
    CALL_NOT_ACTIVE,
    NOT_WAITING_FOR_CONFIRMATION,
    DEADLINE_EXPIRED,
}

/**
 * One manual "Disconnect Test Call" attempt (POC verification drawer).
 */
data class TestRecord(
    val callId: Int,
    val direction: Int,
    val stateAtRequest: Int,
    val requestedAtElapsedMs: Long,
    val endedAtElapsedMs: Long? = null,
    val outcome: DisconnectOutcome = DisconnectOutcome.PENDING,
    val remoteConfirmed: Boolean? = null,
)

/**
 * Independent per-call duration monitoring session.
 * All timestamps are monotonic SystemClock.elapsedRealtime() milliseconds.
 */
data class CallSession(
    val sessionId: String = UUID.randomUUID().toString(),
    val callId: String = "",
    val startedAt: Long = 0L,
    val nextCheckAt: Long? = null,
    val confirmationDeadline: Long? = null,
    val snoozeCount: Int = 0,
    val protectionEnabled: Boolean = true,
    val terminationReason: TerminationReason? = null,
    // Supporting runtime fields for serialized state & UI rendering:
    val state: SessionState = SessionState.IDLE,
    val confirmationId: String? = null,
    val confirmationProcessed: Boolean = false,
    val remainingMsWhilePaused: Long? = null,
    val confirmationRemainingSeconds: Int = 0,
    val secondsUntilNextCheck: Int = 0,
    val pendingTerminationReason: TerminationReason? = null,
    val disconnectAttemptInFlight: Boolean = false,
    val lastDisconnectAttemptMs: Long = 0L,
    val disconnectFailedMessage: String? = null,
    val alertSuppressedNoSurface: Boolean = false,
    val isEmergency: Boolean = false,
)

data class PhoneAccountOption(
    val handle: PhoneAccountHandle,
    val label: String,
    val subText: String?,
    val isAvailable: Boolean,
)

/** UI-facing immutable view of a tracked call and its own session. */
data class CallView(
    val id: Int,
    val callIdKey: String,
    val state: Int,
    val direction: Int,
    val activeSinceElapsedMs: Long?,
    val phoneNumber: String? = null,
    val session: CallSession = CallSession(),
    val isEmergency: Boolean = false,
    val simAccountLabel: String? = null,
    val perCallProtectionDisabled: Boolean = false,
    val canHold: Boolean = false,
    val canRespondViaText: Boolean = false,
    val isConference: Boolean = false,
    val canMergeConference: Boolean = false,
    val canSeparateFromConference: Boolean = false,
    val conferenceableCallIds: List<Int> = emptyList(),
    val childCallCount: Int = 0,
)

data class StoreState(
    val calls: List<CallView> = emptyList(),
    val records: List<TestRecord> = emptyList(),
    val roleLost: Boolean = false,
    val pendingAccountCallId: Int? = null,
    val availableAccounts: List<PhoneAccountOption> = emptyList(),
    val isCallUiVisible: Boolean = false,
    val canPostPresenceAlert: Boolean = true,
) {
    /** The primary call shown in CallActivity: ACTIVE first, then SELECT_PHONE_ACCOUNT, RINGING, DIALING, HOLDING. */
    val primary: CallView?
        get() = PRIORITY.firstNotNullOfOrNull { s -> calls.firstOrNull { it.state == s } } ?: calls.firstOrNull()

    /** Incoming ringing call arriving while another call is already active or held. */
    val waitingIncomingCall: CallView?
        get() {
            val hasOngoing = calls.any {
                it.state == Call.STATE_ACTIVE || it.state == Call.STATE_HOLDING ||
                    it.state == Call.STATE_DIALING || it.state == Call.STATE_CONNECTING
            }
            if (!hasOngoing) return null
            return calls.firstOrNull { it.state == Call.STATE_RINGING }
        }

    /** Primary call's session (convenience accessor for single-call UI views). */
    val session: CallSession
        get() = primary?.session ?: CallSession()

    /** Secondary call (e.g., held or waiting incoming call) when multiple calls exist. */
    val secondary: CallView?
        get() {
            val p = primary ?: return null
            val waitingId = waitingIncomingCall?.id
            return calls.firstOrNull { it.id != p.id && it.id != waitingId }
        }

    val hasAnyWaitingAlert: Boolean
        get() = calls.any { it.session.state == SessionState.WAITING_FOR_CONFIRMATION }

    private companion object {
        val PRIORITY = listOf(
            Call.STATE_ACTIVE,
            Call.STATE_SELECT_PHONE_ACCOUNT,
            Call.STATE_RINGING,
            Call.STATE_DIALING,
            Call.STATE_CONNECTING,
            Call.STATE_HOLDING,
        )
    }
}

// ---- Pure Decision Logic (unit-tested) ----------------------------------------------------

fun evaluateDisconnect(
    requestedAtMs: Long,
    endedAtMs: Long?,
    nowMs: Long,
    timeoutMs: Long = DISCONNECT_TIMEOUT_MS,
): DisconnectOutcome {
    if (endedAtMs != null) {
        return if (endedAtMs - requestedAtMs <= timeoutMs) {
            DisconnectOutcome.TELECOM_CONFIRMED
        } else {
            DisconnectOutcome.NO_CONFIRMATION
        }
    }
    return if (nowMs - requestedAtMs >= timeoutMs) {
        DisconnectOutcome.NO_CONFIRMATION
    } else {
        DisconnectOutcome.PENDING
    }
}

fun verdictOf(record: TestRecord): Verdict = when {
    record.outcome == DisconnectOutcome.NO_CONFIRMATION -> Verdict.FAIL
    record.remoteConfirmed == false -> Verdict.FAIL
    record.outcome == DisconnectOutcome.TELECOM_CONFIRMED && record.remoteConfirmed == true -> Verdict.PASS
    else -> Verdict.PENDING
}

fun inferDirection(reported: Int, initialState: Int): Int = when {
    reported == Call.Details.DIRECTION_INCOMING || reported == Call.Details.DIRECTION_OUTGOING -> reported
    initialState == Call.STATE_RINGING -> Call.Details.DIRECTION_INCOMING
    initialState == Call.STATE_DIALING ||
        initialState == Call.STATE_CONNECTING ||
        initialState == Call.STATE_SELECT_PHONE_ACCOUNT -> Call.Details.DIRECTION_OUTGOING
    else -> Call.Details.DIRECTION_UNKNOWN
}

/**
 * Validates all 6 safety invariants before accepting a presence confirmation.
 */
fun validateAndSnooze(
    entryState: Int,
    session: CallSession,
    requestedSessionId: String?,
    requestedConfirmationId: String?,
    nowElapsedMs: Long,
    snoozeDurationSeconds: Long,
): Pair<SnoozeResult, CallSession> {
    if (requestedSessionId != null && requestedSessionId != session.sessionId) {
        return SnoozeResult.SESSION_MISMATCH to session
    }
    if (entryState != Call.STATE_ACTIVE) {
        return SnoozeResult.CALL_NOT_ACTIVE to session
    }
    if (session.state != SessionState.WAITING_FOR_CONFIRMATION) {
        return SnoozeResult.NOT_WAITING_FOR_CONFIRMATION to session
    }
    if (session.confirmationProcessed) {
        return SnoozeResult.ALREADY_PROCESSED to session
    }
    if (session.confirmationId == null ||
        (requestedConfirmationId != null && requestedConfirmationId != session.confirmationId)
    ) {
        return SnoozeResult.CONFIRMATION_MISMATCH to session
    }
    val deadline = session.confirmationDeadline
    if (deadline == null || nowElapsedMs >= deadline) {
        return SnoozeResult.DEADLINE_EXPIRED to session
    }

    val nextCheck = nowElapsedMs + (snoozeDurationSeconds * 1000L)
    val updated = session.copy(
        state = SessionState.SNOOZED,
        nextCheckAt = nextCheck,
        confirmationDeadline = null,
        confirmationId = null,
        confirmationProcessed = true,
        snoozeCount = session.snoozeCount + 1,
        confirmationRemainingSeconds = 0,
        secondsUntilNextCheck = snoozeDurationSeconds.toInt(),
        remainingMsWhilePaused = null,
        alertSuppressedNoSurface = false,
    )
    return SnoozeResult.ACCEPTED to updated
}

data class TimerTickEffect(
    val updatedSession: CallSession,
    val shouldStartVibration: Boolean = false,
    val shouldStopVibration: Boolean = false,
    val shouldAutoDisconnect: Boolean = false,
    val logEvent: String? = null,
)

/**
 * Pure per-call timer transition logic.
 * - Uses monotonic elapsedRealtime timestamps.
 * - Sleep-safe: if execution resumes well past a missed deadline, grants a fresh confirmation window.
 * - Fail-safe: never auto-disconnects when no alert surface is available.
 */
fun evaluateSessionTick(
    entryState: Int,
    session: CallSession,
    nowElapsedMs: Long,
    confirmationWindowSeconds: Long,
    canPresentAlert: Boolean,
    isExempt: Boolean,
    confirmationIdFactory: () -> String = { UUID.randomUUID().toString() },
): TimerTickEffect {
    if (entryState != Call.STATE_ACTIVE) {
        return TimerTickEffect(updatedSession = session)
    }
    if (isExempt || !session.protectionEnabled) {
        val cleared = session.copy(
            nextCheckAt = null,
            confirmationDeadline = null,
            confirmationId = null,
            confirmationRemainingSeconds = 0,
            secondsUntilNextCheck = 0,
            alertSuppressedNoSurface = false,
            state = if (session.state == SessionState.WAITING_FOR_CONFIRMATION) SessionState.ACTIVE else session.state,
        )
        return TimerTickEffect(
            updatedSession = cleared,
            shouldStopVibration = session.state == SessionState.WAITING_FOR_CONFIRMATION,
        )
    }

    val windowMs = confirmationWindowSeconds * 1000L
    return when (session.state) {
        SessionState.ACTIVE, SessionState.SNOOZED -> {
            val threshold = session.nextCheckAt ?: return TimerTickEffect(session)
            if (nowElapsedMs >= threshold) {
                val newConfId = confirmationIdFactory()
                val newDeadline = nowElapsedMs + windowMs
                val sleptPast = nowElapsedMs > threshold + windowMs
                val updated = session.copy(
                    state = SessionState.WAITING_FOR_CONFIRMATION,
                    confirmationId = newConfId,
                    confirmationProcessed = false,
                    confirmationDeadline = newDeadline,
                    confirmationRemainingSeconds = confirmationWindowSeconds.toInt(),
                    secondsUntilNextCheck = 0,
                    alertSuppressedNoSurface = !canPresentAlert,
                )
                val msg = if (sleptPast) {
                    "Device resumed after delayed timer; granting fresh confirmation window (${confirmationWindowSeconds}s)"
                } else {
                    "Call duration limit reached; requesting presence confirmation (${confirmationWindowSeconds}s)"
                }
                TimerTickEffect(
                    updatedSession = updated,
                    shouldStartVibration = canPresentAlert,
                    logEvent = msg,
                )
            } else {
                val secs = ((threshold - nowElapsedMs) / 1000L).coerceAtLeast(0L).toInt()
                TimerTickEffect(session.copy(secondsUntilNextCheck = secs))
            }
        }
        SessionState.WAITING_FOR_CONFIRMATION -> {
            val deadline = session.confirmationDeadline ?: return TimerTickEffect(session)
            if (nowElapsedMs >= deadline) {
                // Fail-safe: DO NOT disconnect if user had no available alert surface.
                if (!canPresentAlert || session.alertSuppressedNoSurface) {
                    return TimerTickEffect(
                        updatedSession = session.copy(
                            confirmationRemainingSeconds = 0,
                            alertSuppressedNoSurface = true,
                        ),
                        shouldStopVibration = true,
                        logEvent = "Auto-disconnect suppressed: no available confirmation alert surface",
                    )
                }
                // Sleep-safe: if deadline was missed by > windowMs, grant a fresh window instead of instant kill.
                if (nowElapsedMs > deadline + windowMs) {
                    val freshDeadline = nowElapsedMs + windowMs
                    return TimerTickEffect(
                        updatedSession = session.copy(
                            confirmationId = confirmationIdFactory(),
                            confirmationProcessed = false,
                            confirmationDeadline = freshDeadline,
                            confirmationRemainingSeconds = confirmationWindowSeconds.toInt(),
                            alertSuppressedNoSurface = false,
                        ),
                        shouldStartVibration = true,
                        logEvent = "Missed confirmation deadline during sleep; granting fresh window (${confirmationWindowSeconds}s)",
                    )
                }
                val disconnecting = session.copy(
                    state = SessionState.DISCONNECTING,
                    confirmationRemainingSeconds = 0,
                    confirmationId = null,
                    pendingTerminationReason = TerminationReason.PRESENCE_TIMEOUT,
                )
                TimerTickEffect(
                    updatedSession = disconnecting,
                    shouldStopVibration = true,
                    shouldAutoDisconnect = true,
                    logEvent = "Presence confirmation timed out; requesting disconnect",
                )
            } else {
                val remain = ((deadline - nowElapsedMs) / 1000L).coerceAtLeast(0L).toInt()
                TimerTickEffect(session.copy(confirmationRemainingSeconds = remain))
            }
        }
        else -> TimerTickEffect(session)
    }
}

fun resolveFinalTerminationReason(
    pendingReason: TerminationReason?,
    telecomDisconnectCode: Int?,
    direction: Int,
    hadBeenActive: Boolean,
): TerminationReason {
    if (pendingReason != null) return pendingReason
    return when (telecomDisconnectCode) {
        DisconnectCause.LOCAL -> TerminationReason.USER_ENDED
        DisconnectCause.REMOTE -> TerminationReason.REMOTE_ENDED
        DisconnectCause.REJECTED -> TerminationReason.REJECTED
        DisconnectCause.MISSED -> TerminationReason.MISSED
        DisconnectCause.ERROR,
        DisconnectCause.BUSY,
        DisconnectCause.RESTRICTED,
        DisconnectCause.CONNECTION_MANAGER_NOT_SUPPORTED,
        -> TerminationReason.CONNECTION_FAILED
        else -> when {
            direction == Call.Details.DIRECTION_INCOMING && !hadBeenActive -> TerminationReason.MISSED
            else -> TerminationReason.UNKNOWN
        }
    }
}

fun resolveCallType(
    direction: Int,
    terminationReason: TerminationReason,
    hadBeenActive: Boolean,
): CallType = when {
    direction == Call.Details.DIRECTION_OUTGOING -> CallType.OUTGOING
    terminationReason == TerminationReason.REJECTED -> CallType.REJECTED
    terminationReason == TerminationReason.MISSED -> CallType.MISSED
    direction == Call.Details.DIRECTION_INCOMING && !hadBeenActive -> CallType.MISSED
    direction == Call.Details.DIRECTION_INCOMING -> CallType.INCOMING
    else -> CallType.UNKNOWN
}

/** Human-friendly connection/end label for CallActivity & ongoing notifications. */
fun formatCallStateLabel(state: Int, reason: TerminationReason? = null): String = when (state) {
    Call.STATE_SELECT_PHONE_ACCOUNT -> "Choose SIM…"
    Call.STATE_CONNECTING -> "Connecting…"
    Call.STATE_DIALING -> "Dialing…"
    Call.STATE_RINGING -> "Incoming call"
    Call.STATE_HOLDING -> "On hold (Timer paused)"
    Call.STATE_DISCONNECTING -> "Ending call…"
    Call.STATE_DISCONNECTED -> when (reason) {
        TerminationReason.PRESENCE_TIMEOUT -> "Auto-ended"
        TerminationReason.REJECTED -> "Declined"
        TerminationReason.MISSED -> "Missed"
        TerminationReason.CONNECTION_FAILED -> "Call failed"
        else -> "Call ended"
    }
    Call.STATE_ACTIVE -> "Connected"
    else -> CallStateNames.state(state)
}

/**
 * Process-wide holder of Telecom Call objects handed to us by [POCInCallService].
 * Serializes all state transitions and manages an independent [CallSession] per call.
 */
object ActiveCallStore {
    private class Entry(
        val id: Int,
        val callIdKey: String,
        val call: Call,
        val direction: Int,
        var state: Int,
        val startWallTimeMs: Long,
        var connectedWallTimeMs: Long? = null,
        var activeSinceElapsedMs: Long? = null,
        var lastActiveResumedElapsedMs: Long? = null,
        var accumulatedActiveMs: Long = 0L,
        var hadBeenActive: Boolean = false,
        var phoneNumber: String?,
        var simAccountLabel: String? = null,
        var isEmergency: Boolean = false,
        var perCallProtectionDisabled: Boolean = false,
        var session: CallSession,
    )

    private val stateLock = Any()
    private val entries = ArrayList<Entry>()
    private var records: List<TestRecord> = emptyList()
    private var nextId = 1
    private val handler = Handler(Looper.getMainLooper())

    private var roleLost: Boolean = false
    private var pendingAccountCallId: Int? = null
    private var availableAccounts: List<PhoneAccountOption> = emptyList()
    private var isCallUiVisible: Boolean = false
    private var canPostPresenceAlert: Boolean = true
    private var pendingAnswerAfterHold: Pair<Int, Int>? = null // activeCallId to incomingCallId
    private var pendingAnswerAfterEnd: Pair<Int, Int>? = null  // activeCallId to incomingCallId
    private var timerRunning = false

    private val tickerRunnable = object : Runnable {
        override fun run() {
            onTimerTick()
            val shouldContinue = synchronized(stateLock) { timerRunning }
            if (shouldContinue) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    private val _state = MutableStateFlow(StoreState())
    val state: StateFlow<StoreState> = _state.asStateFlow()

    private val _isSpeakerOn = MutableStateFlow(false)
    val isSpeakerOn: StateFlow<Boolean> = _isSpeakerOn.asStateFlow()

    private val _audioRouting = MutableStateFlow(AudioRoutingState())
    val audioRouting: StateFlow<AudioRoutingState> = _audioRouting.asStateFlow()

    fun updateSpeakerState(on: Boolean) {
        _isSpeakerOn.value = on
    }

    fun updateAudioRouting(routing: AudioRoutingState) {
        _audioRouting.value = routing
        _isSpeakerOn.value = routing.isSpeakerOn
    }

    fun updateMuteOnly(muted: Boolean) {
        _audioRouting.value = _audioRouting.value.copy(isMuted = muted)
    }

    fun toggleMute() {
        POCInCallService.setMutedState(!_audioRouting.value.isMuted)
    }

    fun selectAudioOption(option: AudioOption) {
        POCInCallService.selectAudioOption(option)
    }

    fun setCallUiVisible(visible: Boolean) {
        synchronized(stateLock) {
            isCallUiVisible = visible
        }
        publish()
    }

    fun updateAlertCapability(canPost: Boolean) {
        synchronized(stateLock) {
            canPostPresenceAlert = canPost
        }
    }

    fun toggleSpeaker() {
        POCInCallService.setSpeaker(!_isSpeakerOn.value)
    }

    fun playDtmf(digit: Char) {
        val call = primaryCall() ?: return
        try {
            call.playDtmfTone(digit)
            handler.postDelayed({
                try {
                    call.stopDtmfTone()
                } catch (_: Exception) {}
            }, 200L)
            // Privacy rule: NEVER log DTMF digits (may contain PINs/OTPs).
            CallStateLogger.debug("DTMF", "Sent DTMF tone")
        } catch (e: Exception) {
            CallStateLogger.debug("DTMF", "Failed to send DTMF tone: ${e.javaClass.simpleName}")
        }
    }

    // ---- Role & Policy Lifecycle ----------------------------------------------------------

    fun updateDialerRoleHeld(held: Boolean) {
        var stopVibe = false
        synchronized(stateLock) {
            roleLost = !held
            if (!held) {
                // Immediately disable monitoring & cancel all pending auto-disconnects.
                for (entry in entries) {
                    entry.session = entry.session.copy(
                        protectionEnabled = false,
                        nextCheckAt = null,
                        confirmationDeadline = null,
                        confirmationId = null,
                        confirmationRemainingSeconds = 0,
                        secondsUntilNextCheck = 0,
                        state = if (entry.session.state == SessionState.WAITING_FOR_CONFIRMATION) {
                            SessionState.ACTIVE
                        } else {
                            entry.session.state
                        },
                    )
                }
                stopVibe = true
                CallStateLogger.log("ROLE", "ROLE_DIALER lost; monitoring disabled and pending alerts canceled")
            }
        }
        if (stopVibe) CallVibrator.stop()
        publish()
    }

    /**
     * Re-evaluates all active calls when policy changes (global toggle, exclusions, limits).
     */
    fun onPolicyChanged(policy: CallPolicy) {
        val now = SystemClock.elapsedRealtime()
        var stopVibe = false
        synchronized(stateLock) {
            for (entry in entries) {
                val isConf = isConferenceCall(entry.call)
                val exempt = isConf || roleLost || CallPolicyRepository.isCallExempt(
                    phoneNumber = entry.phoneNumber,
                    isEmergency = entry.isEmergency,
                    perCallProtectionDisabled = entry.perCallProtectionDisabled,
                    policy = policy,
                )
                if (exempt) {
                    entry.session = entry.session.copy(
                        protectionEnabled = false,
                        nextCheckAt = null,
                        confirmationDeadline = null,
                        confirmationId = null,
                        remainingMsWhilePaused = null,
                        confirmationRemainingSeconds = 0,
                        secondsUntilNextCheck = 0,
                        alertSuppressedNoSurface = false,
                        state = if (entry.session.state == SessionState.WAITING_FOR_CONFIRMATION) {
                            SessionState.ACTIVE
                        } else {
                            entry.session.state
                        },
                    )
                } else if (!entry.session.protectionEnabled && !entry.perCallProtectionDisabled && !entry.isEmergency && !isConf) {
                    // Protection re-enabled mid-call: start fresh window safely (never instant-disconnect).
                    val next = if (entry.state == Call.STATE_ACTIVE) {
                        now + (policy.maxDurationSeconds * 1000L)
                    } else {
                        null
                    }
                    entry.session = entry.session.copy(
                        protectionEnabled = true,
                        nextCheckAt = next,
                        secondsUntilNextCheck = if (next != null) policy.maxDurationSeconds.toInt() else 0,
                        state = if (entry.state == Call.STATE_ACTIVE) SessionState.ACTIVE else entry.session.state,
                    )
                }
            }
            if (entries.none { it.session.state == SessionState.WAITING_FOR_CONFIRMATION }) {
                stopVibe = true
            }
        }
        if (stopVibe) CallVibrator.stop()
        publish()
    }

    fun setCallProtectionEnabled(callId: Int, enabled: Boolean) {
        val now = SystemClock.elapsedRealtime()
        var stopVibe = false
        synchronized(stateLock) {
            val entry = entries.firstOrNull { it.id == callId } ?: return
            if (entry.isEmergency) {
                // Emergency calls are always excluded.
                return
            }
            entry.perCallProtectionDisabled = !enabled
            if (!enabled) {
                entry.session = entry.session.copy(
                    protectionEnabled = false,
                    nextCheckAt = null,
                    confirmationDeadline = null,
                    confirmationId = null,
                    remainingMsWhilePaused = null,
                    confirmationRemainingSeconds = 0,
                    secondsUntilNextCheck = 0,
                    alertSuppressedNoSurface = false,
                    state = if (entry.session.state == SessionState.WAITING_FOR_CONFIRMATION) {
                        SessionState.ACTIVE
                    } else {
                        entry.session.state
                    },
                )
                CallStateLogger.log("POLICY", "Protection disabled for call #${entry.id}")
            } else {
                val policy = CallPolicyRepository.getPolicy()
                val exempt = roleLost || CallPolicyRepository.isCallExempt(
                    entry.phoneNumber,
                    entry.isEmergency,
                    perCallProtectionDisabled = false,
                    policy = policy,
                )
                val next = if (!exempt && entry.state == Call.STATE_ACTIVE) {
                    now + (policy.maxDurationSeconds * 1000L)
                } else {
                    null
                }
                entry.session = entry.session.copy(
                    protectionEnabled = !exempt,
                    nextCheckAt = next,
                    secondsUntilNextCheck = if (next != null) policy.maxDurationSeconds.toInt() else 0,
                )
                CallStateLogger.log("POLICY", "Protection re-enabled for call #${entry.id}")
            }
            if (entries.none { it.session.state == SessionState.WAITING_FOR_CONFIRMATION }) {
                stopVibe = true
            }
        }
        if (stopVibe) CallVibrator.stop()
        publish()
    }

    // ---- Called by POCInCallService -------------------------------------------------------

    fun onCallAdded(
        call: Call,
        simAccountLabel: String? = null,
        isRoleHeld: Boolean = true,
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val initial = stateOf(call)
        val reported = call.details?.callDirection ?: Call.Details.DIRECTION_UNKNOWN
        val phoneNum = extractNumber(call)
        val isEmergency = detectEmergency(call, phoneNum)
        val isConf = isConferenceCall(call)
        val policy = CallPolicyRepository.getPolicy()

        synchronized(stateLock) {
            roleLost = !isRoleHeld
            val id = nextId++
            val callKey = UUID.randomUUID().toString()
            val exempt = isConf || roleLost || CallPolicyRepository.isCallExempt(
                phoneNumber = phoneNum,
                isEmergency = isEmergency,
                perCallProtectionDisabled = false,
                policy = policy,
            )
            // On process recreation with an already-active call, start a fresh policy window safely.
            val initialThreshold = if (initial == Call.STATE_ACTIVE && !exempt) {
                nowElapsed + (policy.maxDurationSeconds * 1000L)
            } else {
                null
            }
            val session = CallSession(
                sessionId = UUID.randomUUID().toString(),
                callId = callKey,
                startedAt = nowElapsed,
                nextCheckAt = initialThreshold,
                protectionEnabled = !exempt,
                isEmergency = isEmergency,
                state = mapTelecomToSessionState(initial),
                secondsUntilNextCheck = if (initialThreshold != null) policy.maxDurationSeconds.toInt() else 0,
            )
            val entry = Entry(
                id = id,
                callIdKey = callKey,
                call = call,
                direction = inferDirection(reported, initial),
                state = initial,
                startWallTimeMs = nowWall,
                connectedWallTimeMs = if (initial == Call.STATE_ACTIVE) nowWall else null,
                activeSinceElapsedMs = if (initial == Call.STATE_ACTIVE) nowElapsed else null,
                lastActiveResumedElapsedMs = if (initial == Call.STATE_ACTIVE) nowElapsed else null,
                hadBeenActive = initial == Call.STATE_ACTIVE,
                phoneNumber = phoneNum,
                simAccountLabel = simAccountLabel,
                isEmergency = isEmergency,
                session = session,
            )
            entries.add(entry)
            CallStateLogger.log(
                "CALL",
                "onCallAdded #${entry.id} dir=${CallStateNames.direction(entry.direction)} " +
                    "state=${CallStateNames.state(initial)} emergency=$isEmergency protected=${!exempt}",
            )
            ensureTimerLocked()
        }
        publish()
    }

    fun onStateChanged(call: Call, newState: Int, simAccountLabel: String? = null) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        var stopVibe = false

        synchronized(stateLock) {
            val entry = findLocked(call) ?: return
            val old = entry.state
            entry.state = newState
            if (entry.phoneNumber == null) {
                entry.phoneNumber = extractNumber(call)
            }
            if (!simAccountLabel.isNullOrBlank()) {
                entry.simAccountLabel = simAccountLabel
            }
            val nowEmergency = detectEmergency(call, entry.phoneNumber)
            if (nowEmergency && !entry.isEmergency) {
                entry.isEmergency = true
            }

            if (old == Call.STATE_SELECT_PHONE_ACCOUNT && newState != Call.STATE_SELECT_PHONE_ACCOUNT) {
                if (pendingAccountCallId == entry.id) {
                    pendingAccountCallId = null
                    availableAccounts = emptyList()
                }
            }

            CallStateLogger.log(
                "CALL",
                "#${entry.id} ${CallStateNames.state(old)} -> ${CallStateNames.state(newState)}",
            )

            updateEntrySessionLocked(entry, old, newState, nowElapsed, nowWall)
            if (newState == Call.STATE_DISCONNECTED) {
                markTestEndedLocked(entry, "state=DISCONNECTED")
            }

            val answerAfterHoldTarget = pendingAnswerAfterHold?.let { (heldId, waitingId) ->
                if (entry.id == heldId && newState == Call.STATE_HOLDING) {
                    pendingAnswerAfterHold = null
                    waitingId
                } else {
                    null
                }
            }
            val answerAfterEndTarget = pendingAnswerAfterEnd?.let { (endedId, waitingId) ->
                if (entry.id == endedId && newState == Call.STATE_DISCONNECTED) {
                    pendingAnswerAfterEnd = null
                    waitingId
                } else {
                    null
                }
            }

            // Safety rule: suspend presence auto-disconnect on conference calls.
            if (isConferenceCall(entry.call)) {
                entry.session = entry.session.copy(
                    protectionEnabled = false,
                    nextCheckAt = null,
                    confirmationDeadline = null,
                    confirmationId = null,
                    confirmationRemainingSeconds = 0,
                    secondsUntilNextCheck = 0,
                    state = if (entry.session.state == SessionState.WAITING_FOR_CONFIRMATION) {
                        SessionState.ACTIVE
                    } else {
                        entry.session.state
                    },
                )
            }

            if (entries.none { it.session.state == SessionState.WAITING_FOR_CONFIRMATION }) {
                stopVibe = true
            }
            ensureTimerLocked()
            if (answerAfterHoldTarget != null || answerAfterEndTarget != null) {
                handler.post {
                    answerAfterHoldTarget?.let { answer(it) }
                    answerAfterEndTarget?.let { answer(it) }
                }
            }
        }
        if (stopVibe) CallVibrator.stop()
        publish()
    }

    fun onCallRemoved(call: Call): CallRecord? {
        val nowElapsed = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val recordToSave: CallRecord?
        val callIdKey: String
        var stopVibe = false

        synchronized(stateLock) {
            val entry = findLocked(call) ?: return null
            callIdKey = entry.callIdKey
            CallStateLogger.log("CALL", "onCallRemoved #${entry.id}")
            markTestEndedLocked(entry, "onCallRemoved")

            // Finalize accumulated active duration.
            if (entry.state == Call.STATE_ACTIVE && entry.lastActiveResumedElapsedMs != null) {
                entry.accumulatedActiveMs += (nowElapsed - entry.lastActiveResumedElapsedMs!!).coerceAtLeast(0L)
                entry.lastActiveResumedElapsedMs = null
            }
            val durationSec = (entry.accumulatedActiveMs / 1000L).coerceAtLeast(0L)

            val disconnectCode = try {
                entry.call.details?.disconnectCause?.code
            } catch (_: Exception) {
                null
            }
            val finalReason = resolveFinalTerminationReason(
                pendingReason = entry.session.pendingTerminationReason,
                telecomDisconnectCode = disconnectCode,
                direction = entry.direction,
                hadBeenActive = entry.hadBeenActive,
            )
            val callType = resolveCallType(entry.direction, finalReason, entry.hadBeenActive)

            entry.session = entry.session.copy(
                state = SessionState.DISCONNECTED,
                terminationReason = finalReason,
                disconnectAttemptInFlight = false,
            )

            recordToSave = CallRecord(
                callId = entry.callIdKey,
                phoneNumber = entry.phoneNumber ?: "Unknown",
                callType = callType,
                startTimestamp = entry.startWallTimeMs,
                connectedTimestamp = entry.connectedWallTimeMs,
                endTimestamp = nowWall,
                durationSeconds = durationSec,
                terminationReason = finalReason,
                simAccount = entry.simAccountLabel,
                snoozeCount = entry.session.snoozeCount,
                protectionEnabled = entry.session.protectionEnabled,
            )

            if (pendingAccountCallId == entry.id) {
                pendingAccountCallId = null
                availableAccounts = emptyList()
            }
            val answerAfterEndTarget = pendingAnswerAfterEnd?.let { (endedId, waitingId) ->
                if (entry.id == endedId) {
                    pendingAnswerAfterEnd = null
                    waitingId
                } else {
                    null
                }
            }
            entries.remove(entry)
            if (entries.none { it.session.state == SessionState.WAITING_FOR_CONFIRMATION }) {
                stopVibe = true
            }
            ensureTimerLocked()
            if (answerAfterEndTarget != null) {
                handler.post { answer(answerAfterEndTarget) }
            }
        }

        CallRecorder.stopRecordingForCall(callIdKey)
        if (stopVibe) CallVibrator.stop()
        recordToSave?.let { CallHistoryRepository.addRecord(it) }
        publish()
        return recordToSave
    }

    // ---- Dual-SIM Account Selection -------------------------------------------------------

    fun setPendingPhoneAccounts(call: Call, accounts: List<PhoneAccountOption>) {
        synchronized(stateLock) {
            val entry = findLocked(call) ?: return
            pendingAccountCallId = entry.id
            availableAccounts = accounts
        }
        publish()
    }

    fun selectPhoneAccount(callId: Int, handle: PhoneAccountHandle) {
        val call: Call
        synchronized(stateLock) {
            val entry = entries.firstOrNull { it.id == callId } ?: return
            call = entry.call
            if (pendingAccountCallId == callId) {
                pendingAccountCallId = null
                availableAccounts = emptyList()
            }
        }
        try {
            CallStateLogger.log("SIM", "User selected SIM account for call #$callId")
            call.phoneAccountSelected(handle, false)
        } catch (e: Exception) {
            CallStateLogger.log("SIM", "Failed selecting SIM account: ${e.javaClass.simpleName}")
        }
        publish()
    }

    fun cancelAccountSelection(callId: Int) {
        disconnectCall(callId, TerminationReason.USER_ENDED)
        synchronized(stateLock) {
            if (pendingAccountCallId == callId) {
                pendingAccountCallId = null
                availableAccounts = emptyList()
            }
        }
        publish()
    }

    // ---- Timer & Serialized State Machine -------------------------------------------------

    private fun updateEntrySessionLocked(
        entry: Entry,
        oldState: Int,
        newState: Int,
        nowElapsed: Long,
        nowWall: Long,
    ) {
        val policy = CallPolicyRepository.getPolicy()
        when (newState) {
            Call.STATE_RINGING -> {
                entry.session = entry.session.copy(state = SessionState.RINGING)
            }
            Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT -> {
                entry.session = entry.session.copy(state = SessionState.CONNECTING)
            }
            Call.STATE_HOLDING -> {
                // Accumulate active time while leaving ACTIVE.
                if (oldState == Call.STATE_ACTIVE && entry.lastActiveResumedElapsedMs != null) {
                    entry.accumulatedActiveMs += (nowElapsed - entry.lastActiveResumedElapsedMs!!).coerceAtLeast(0L)
                    entry.lastActiveResumedElapsedMs = null
                }
                // Explicit product behavior: suspend monitoring & clear alert while call is on hold.
                val remaining = entry.session.nextCheckAt?.let { (it - nowElapsed).coerceAtLeast(0L) }
                    ?: entry.session.remainingMsWhilePaused
                entry.session = entry.session.copy(
                    state = SessionState.HOLDING,
                    remainingMsWhilePaused = remaining,
                    nextCheckAt = null,
                    confirmationDeadline = null,
                    confirmationId = null,
                    confirmationRemainingSeconds = 0,
                    alertSuppressedNoSurface = false,
                )
            }
            Call.STATE_ACTIVE -> {
                if (!entry.hadBeenActive) {
                    entry.hadBeenActive = true
                    entry.connectedWallTimeMs = nowWall
                    entry.activeSinceElapsedMs = nowElapsed
                }
                if (entry.lastActiveResumedElapsedMs == null) {
                    entry.lastActiveResumedElapsedMs = nowElapsed
                }
                val exempt = roleLost || CallPolicyRepository.isCallExempt(
                    entry.phoneNumber,
                    entry.isEmergency,
                    entry.perCallProtectionDisabled,
                    policy,
                )
                if (exempt) {
                    entry.session = entry.session.copy(
                        state = SessionState.ACTIVE,
                        protectionEnabled = false,
                        nextCheckAt = null,
                        confirmationDeadline = null,
                        confirmationId = null,
                        remainingMsWhilePaused = null,
                    )
                } else if (entry.session.state != SessionState.WAITING_FOR_CONFIRMATION &&
                    entry.session.state != SessionState.SNOOZED
                ) {
                    val durationMs = entry.session.remainingMsWhilePaused ?: (policy.maxDurationSeconds * 1000L)
                    val threshold = nowElapsed + durationMs
                    entry.session = entry.session.copy(
                        state = SessionState.ACTIVE,
                        protectionEnabled = true,
                        nextCheckAt = threshold,
                        remainingMsWhilePaused = null,
                        secondsUntilNextCheck = (durationMs / 1000L).coerceAtLeast(0L).toInt(),
                    )
                }
            }
            Call.STATE_DISCONNECTING -> {
                if (oldState == Call.STATE_ACTIVE && entry.lastActiveResumedElapsedMs != null) {
                    entry.accumulatedActiveMs += (nowElapsed - entry.lastActiveResumedElapsedMs!!).coerceAtLeast(0L)
                    entry.lastActiveResumedElapsedMs = null
                }
                entry.session = entry.session.copy(
                    state = SessionState.DISCONNECTING,
                    confirmationId = null,
                    confirmationDeadline = null,
                )
            }
            Call.STATE_DISCONNECTED -> {
                if (oldState == Call.STATE_ACTIVE && entry.lastActiveResumedElapsedMs != null) {
                    entry.accumulatedActiveMs += (nowElapsed - entry.lastActiveResumedElapsedMs!!).coerceAtLeast(0L)
                    entry.lastActiveResumedElapsedMs = null
                }
                entry.session = entry.session.copy(
                    state = SessionState.DISCONNECTED,
                    confirmationId = null,
                    confirmationDeadline = null,
                    disconnectAttemptInFlight = false,
                )
            }
        }
    }

    private fun ensureTimerLocked() {
        val needsTimer = entries.any {
            it.state == Call.STATE_ACTIVE
        }
        if (needsTimer && !timerRunning) {
            timerRunning = true
            handler.post(tickerRunnable)
        } else if (!needsTimer && timerRunning) {
            timerRunning = false
            handler.removeCallbacks(tickerRunnable)
        }
    }

    private fun onTimerTick() {
        val now = SystemClock.elapsedRealtime()
        val policy = CallPolicyRepository.getPolicy()
        var startVibe = false
        var stopVibe = false
        val toDisconnect = mutableListOf<Int>()

        synchronized(stateLock) {
            val canPresentAlert = isCallUiVisible || canPostPresenceAlert
            for (entry in entries) {
                if (entry.state != Call.STATE_ACTIVE) continue
                val isConf = isConferenceCall(entry.call)
                val exempt = isConf || roleLost || CallPolicyRepository.isCallExempt(
                    entry.phoneNumber,
                    entry.isEmergency,
                    entry.perCallProtectionDisabled,
                    policy,
                )
                val effect = evaluateSessionTick(
                    entryState = entry.state,
                    session = entry.session,
                    nowElapsedMs = now,
                    confirmationWindowSeconds = policy.confirmationWindowSeconds,
                    canPresentAlert = canPresentAlert,
                    isExempt = exempt,
                )
                entry.session = effect.updatedSession
                effect.logEvent?.let { CallStateLogger.log("LIMIT", "#${entry.id} $it") }
                if (effect.shouldStartVibration) startVibe = true
                if (effect.shouldStopVibration) stopVibe = true
                if (effect.shouldAutoDisconnect) toDisconnect.add(entry.id)
            }
            if (entries.any { it.session.state == SessionState.WAITING_FOR_CONFIRMATION && !it.session.alertSuppressedNoSurface }) {
                stopVibe = false
            }
        }

        if (startVibe) CallVibrator.startAlertVibration()
        if (stopVibe) CallVibrator.stop()
        publish()

        for (callId in toDisconnect) {
            disconnectCall(callId, TerminationReason.PRESENCE_TIMEOUT)
        }
    }

    /**
     * User confirms presence ("I'm Here").
     * Strictly validates sessionId, confirmationId, active state, waiting state, deadline, and idempotency.
     */
    fun snooze(
        callId: Int? = null,
        sessionId: String? = null,
        confirmationId: String? = null,
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
    ): SnoozeResult {
        val policy = CallPolicyRepository.getPolicy()
        val result: SnoozeResult
        var shouldStopVibe = false

        synchronized(stateLock) {
            val entry = if (callId != null) {
                entries.firstOrNull { it.id == callId }
            } else {
                primaryEntryLocked()
            }
            if (entry == null) {
                CallStateLogger.log("SNOOZE", "Rejected snooze: call not found (callId=$callId)")
                return SnoozeResult.CALL_NOT_FOUND
            }

            val (res, updated) = validateAndSnooze(
                entryState = entry.state,
                session = entry.session,
                requestedSessionId = sessionId,
                requestedConfirmationId = confirmationId,
                nowElapsedMs = nowElapsedMs,
                snoozeDurationSeconds = policy.snoozeDurationSeconds,
            )
            result = res
            if (res == SnoozeResult.ACCEPTED) {
                entry.session = updated
                CallStateLogger.log(
                    "SNOOZE",
                    "Accepted presence confirmation for #${entry.id}; snoozed ${policy.snoozeDurationSeconds}s (#${updated.snoozeCount})",
                )
                if (entries.none { it.session.state == SessionState.WAITING_FOR_CONFIRMATION }) {
                    shouldStopVibe = true
                }
            } else {
                CallStateLogger.log("SNOOZE", "Rejected snooze for #${entry.id}: $res")
            }
        }

        if (shouldStopVibe) CallVibrator.stop()
        publish()
        return result
    }

    // ---- Call Actions ---------------------------------------------------------------------

    fun primaryCall(): Call? = synchronized(stateLock) { primaryEntryLocked()?.call }

    fun answer(callId: Int? = null) {
        val call: Call
        val id: Int
        synchronized(stateLock) {
            val e = if (callId != null) {
                entries.firstOrNull { it.id == callId && it.state == Call.STATE_RINGING }
            } else {
                entries.firstOrNull { it.state == Call.STATE_RINGING }
            } ?: return
            call = e.call
            id = e.id
        }
        CallStateLogger.log("ACTION", "answer() on #$id")
        try {
            call.answer(VideoProfile.STATE_AUDIO_ONLY)
        } catch (e: Exception) {
            CallStateLogger.log("ACTION", "answer() failed on #$id: ${e.javaClass.simpleName}")
        }
    }

    fun reject(callId: Int? = null) {
        val call: Call
        val id: Int
        synchronized(stateLock) {
            val e = if (callId != null) {
                entries.firstOrNull { it.id == callId && it.state == Call.STATE_RINGING }
            } else {
                entries.firstOrNull { it.state == Call.STATE_RINGING }
            } ?: return
            e.session = e.session.copy(pendingTerminationReason = TerminationReason.REJECTED)
            call = e.call
            id = e.id
        }
        CallStateLogger.log("ACTION", "reject() on #$id")
        try {
            call.reject(false, null)
        } catch (e: Exception) {
            CallStateLogger.log("ACTION", "reject() failed on #$id: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Rejects a ringing call with a Quick SMS reply ONLY when Telecom advertises
     * CAPABILITY_RESPOND_VIA_TEXT and a valid phone number exists.
     */
    fun rejectWithMessage(callId: Int, message: String): Boolean {
        val call: Call
        synchronized(stateLock) {
            val e = entries.firstOrNull { it.id == callId } ?: return false
            val hasCap = hasCapability(e.call, Call.Details.CAPABILITY_RESPOND_VIA_TEXT)
            if (!canQuickReplyViaText(e.state, hasCap, e.phoneNumber)) {
                return false
            }
            e.session = e.session.copy(pendingTerminationReason = TerminationReason.REJECTED)
            call = e.call
        }
        return try {
            CallStateLogger.log("ACTION", "rejectWithMessage() on #$callId")
            call.reject(true, message)
            true
        } catch (e: Exception) {
            CallStateLogger.log("ACTION", "rejectWithMessage() failed: ${e.javaClass.simpleName}")
            false
        }
    }

    fun holdCall(callId: Int) {
        val call = synchronized(stateLock) { entries.firstOrNull { it.id == callId }?.call } ?: return
        try {
            CallStateLogger.log("ACTION", "hold() on #$callId")
            call.hold()
        } catch (e: Exception) {
            CallStateLogger.log("ACTION", "hold() failed on #$callId: ${e.javaClass.simpleName}")
        }
    }

    fun unholdCall(callId: Int) {
        val call = synchronized(stateLock) { entries.firstOrNull { it.id == callId }?.call } ?: return
        try {
            CallStateLogger.log("ACTION", "unhold() on #$callId")
            call.unhold()
        } catch (e: Exception) {
            CallStateLogger.log("ACTION", "unhold() failed on #$callId: ${e.javaClass.simpleName}")
        }
    }

    fun toggleHold(callId: Int) {
        val state = synchronized(stateLock) { entries.firstOrNull { it.id == callId }?.state } ?: return
        if (state == Call.STATE_HOLDING) unholdCall(callId) else holdCall(callId)
    }

    /** Restores a call that was held specifically for an Add Call operation that got cancelled. */
    fun restoreHeldCall(callId: Int) {
        val shouldUnhold = synchronized(stateLock) {
            entries.firstOrNull { it.id == callId }?.state == Call.STATE_HOLDING
        }
        if (shouldUnhold) unholdCall(callId)
    }

    /**
     * Explicit call-waiting sequence:
     * 1. Request hold on [activeCallId].
     * 2. Wait for Telecom confirmation (STATE_HOLDING).
     * 3. Answer [incomingCallId].
     */
    fun holdAndAnswer(activeCallId: Int, incomingCallId: Int) {
        val activeCall: Call
        synchronized(stateLock) {
            val active = entries.firstOrNull { it.id == activeCallId } ?: return
            if (entries.none { it.id == incomingCallId && it.state == Call.STATE_RINGING }) return
            pendingAnswerAfterHold = activeCallId to incomingCallId
            activeCall = active.call
        }
        CallStateLogger.log("ACTION", "holdAndAnswer(hold=#$activeCallId, answer=#$incomingCallId)")
        try {
            activeCall.hold()
        } catch (e: Exception) {
            synchronized(stateLock) { pendingAnswerAfterHold = null }
            CallStateLogger.log("ACTION", "holdAndAnswer hold failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Explicit call-waiting sequence:
     * 1. Disconnect [activeCallId].
     * 2. Wait for Telecom confirmation (STATE_DISCONNECTED / onCallRemoved).
     * 3. Answer [incomingCallId].
     */
    fun endAndAnswer(activeCallId: Int, incomingCallId: Int) {
        synchronized(stateLock) {
            if (entries.none { it.id == activeCallId }) return
            if (entries.none { it.id == incomingCallId && it.state == Call.STATE_RINGING }) return
            pendingAnswerAfterEnd = activeCallId to incomingCallId
        }
        CallStateLogger.log("ACTION", "endAndAnswer(end=#$activeCallId, answer=#$incomingCallId)")
        disconnectCall(activeCallId, TerminationReason.USER_ENDED)
    }

    /** Combine two conferenceable calls using call.conference(otherCall). */
    fun combineConference(callId: Int, otherCallId: Int) {
        val pair = synchronized(stateLock) {
            val first = entries.firstOrNull { it.id == callId }?.call ?: return@synchronized null
            val second = entries.firstOrNull { it.id == otherCallId }?.call ?: return@synchronized null
            first to second
        } ?: return
        try {
            CallStateLogger.log("CONF", "call.conference(#$callId, #$otherCallId)")
            pair.first.conference(pair.second)
        } catch (e: Exception) {
            CallStateLogger.log("CONF", "conference() failed: ${e.javaClass.simpleName}")
        }
    }

    /** Merge calls within an existing conference using call.mergeConference(). */
    fun mergeConference(callId: Int) {
        val call = synchronized(stateLock) {
            val e = entries.firstOrNull { it.id == callId } ?: return@synchronized null
            if (!hasCapability(e.call, Call.Details.CAPABILITY_MERGE_CONFERENCE)) return@synchronized null
            e.call
        } ?: return
        try {
            CallStateLogger.log("CONF", "call.mergeConference(#$callId)")
            call.mergeConference()
        } catch (e: Exception) {
            CallStateLogger.log("CONF", "mergeConference() failed: ${e.javaClass.simpleName}")
        }
    }

    /** Separate a participant using call.splitFromConference(). */
    fun splitFromConference(callId: Int) {
        val call = synchronized(stateLock) {
            val e = entries.firstOrNull { it.id == callId } ?: return@synchronized null
            if (!hasCapability(e.call, Call.Details.CAPABILITY_SEPARATE_FROM_CONFERENCE)) return@synchronized null
            e.call
        } ?: return
        try {
            CallStateLogger.log("CONF", "call.splitFromConference(#$callId)")
            call.splitFromConference()
        } catch (e: Exception) {
            CallStateLogger.log("CONF", "splitFromConference() failed: ${e.javaClass.simpleName}")
        }
    }

    fun swapCalls() {
        val activeCall: Call?
        val heldCall: Call?
        synchronized(stateLock) {
            activeCall = entries.firstOrNull { it.state == Call.STATE_ACTIVE }?.call
            heldCall = entries.firstOrNull { it.state == Call.STATE_HOLDING }?.call
        }
        try {
            if (activeCall != null && heldCall != null) {
                activeCall.hold()
                heldCall.unhold()
            } else if (heldCall != null) {
                heldCall.unhold()
            } else if (activeCall != null) {
                activeCall.hold()
            }
        } catch (e: Exception) {
            CallStateLogger.log("ACTION", "swapCalls() failed: ${e.javaClass.simpleName}")
        }
    }

    fun disconnectCall(callId: Int?, reason: TerminationReason = TerminationReason.USER_ENDED) {
        val now = SystemClock.elapsedRealtime()
        val call: Call
        val targetId: Int
        val record: TestRecord

        synchronized(stateLock) {
            val e = if (callId != null) {
                entries.firstOrNull { it.id == callId }
            } else {
                primaryEntryLocked()
            }
            if (e == null) {
                CallStateLogger.log("DISCONNECT", "No call to disconnect (callId=$callId)")
                return
            }
            if (e.state == Call.STATE_RINGING) {
                reject(e.id)
                return
            }
            // Rate-limit repeated disconnect calls so failures do not spam Telecom.
            if (e.session.disconnectAttemptInFlight &&
                now - e.session.lastDisconnectAttemptMs < DISCONNECT_RETRY_COOLDOWN_MS
            ) {
                CallStateLogger.log("DISCONNECT", "Skipping duplicate disconnect on #${e.id} (in flight)")
                return
            }
            e.session = e.session.copy(
                pendingTerminationReason = e.session.pendingTerminationReason ?: reason,
                disconnectAttemptInFlight = true,
                lastDisconnectAttemptMs = now,
                disconnectFailedMessage = null,
            )
            record = TestRecord(
                callId = e.id,
                direction = e.direction,
                stateAtRequest = e.state,
                requestedAtElapsedMs = now,
            )
            records = records + record
            call = e.call
            targetId = e.id
        }

        if (entriesNoneWaiting()) CallVibrator.stop()
        CallStateLogger.log("DISCONNECT", "REQUEST disconnect() on #$targetId reason=$reason")
        publish()

        try {
            call.disconnect()
        } catch (t: Throwable) {
            CallStateLogger.log("DISCONNECT", "disconnect() threw ${t.javaClass.simpleName} on #$targetId")
            synchronized(stateLock) {
                entries.firstOrNull { it.id == targetId }?.let { entry ->
                    entry.session = entry.session.copy(
                        disconnectAttemptInFlight = false,
                        disconnectFailedMessage = "Could not end call automatically. Please hang up manually.",
                        state = mapTelecomToSessionState(entry.state),
                    )
                }
                replaceRecordLocked(record) { it.copy(outcome = DisconnectOutcome.NO_CONFIRMATION) }
            }
            publish()
            return
        }
        handler.postDelayed({ onDisconnectTimeout(targetId, record) }, DISCONNECT_TIMEOUT_MS)
    }

    /** Convenience wrapper for existing UI callers. */
    fun disconnectTest() = disconnectCall(null, TerminationReason.USER_ENDED)

    fun setRemoteResult(remoteCallEnded: Boolean) {
        synchronized(stateLock) {
            val last = records.lastOrNull() ?: return
            replaceRecordLocked(last) { it.copy(remoteConfirmed = remoteCallEnded) }
            CallStateLogger.log("RESULT", "Human check on #${last.callId}: remoteEnded=$remoteCallEnded")
        }
        publish()
    }

    fun cleanup() {
        synchronized(stateLock) {
            timerRunning = false
            handler.removeCallbacks(tickerRunnable)
        }
        CallVibrator.stop()
    }

    // ---- Internals ------------------------------------------------------------------------

    private fun entriesNoneWaiting(): Boolean = synchronized(stateLock) {
        entries.none { it.session.state == SessionState.WAITING_FOR_CONFIRMATION }
    }

    private fun detectEmergency(call: Call, phoneNumber: String?): Boolean {
        try {
            if (call.details?.hasProperty(Call.Details.PROPERTY_EMERGENCY_CALLBACK_MODE) == true) {
                return true
            }
        } catch (_: Exception) {}
        return try {
            !phoneNumber.isNullOrBlank() && PhoneNumberUtils.isEmergencyNumber(phoneNumber)
        } catch (_: Exception) {
            false
        }
    }

    private fun mapTelecomToSessionState(state: Int): SessionState = when (state) {
        Call.STATE_RINGING -> SessionState.RINGING
        Call.STATE_DIALING, Call.STATE_CONNECTING, Call.STATE_SELECT_PHONE_ACCOUNT -> SessionState.CONNECTING
        Call.STATE_ACTIVE -> SessionState.ACTIVE
        Call.STATE_HOLDING -> SessionState.HOLDING
        Call.STATE_DISCONNECTING -> SessionState.DISCONNECTING
        Call.STATE_DISCONNECTED -> SessionState.DISCONNECTED
        else -> SessionState.IDLE
    }

    private fun extractNumber(call: Call): String? {
        val handle = call.details?.handle
        if (handle != null && handle.schemeSpecificPart.isNotBlank()) {
            return handle.schemeSpecificPart
        }
        val name = call.details?.callerDisplayName
        if (!name.isNullOrBlank()) return name
        return null
    }

    private fun onDisconnectTimeout(callId: Int, record: TestRecord) {
        var changed = false
        synchronized(stateLock) {
            val current = records.firstOrNull {
                it.callId == record.callId && it.requestedAtElapsedMs == record.requestedAtElapsedMs
            } ?: return
            if (current.outcome != DisconnectOutcome.PENDING) return
            val now = SystemClock.elapsedRealtime()
            val outcome = evaluateDisconnect(current.requestedAtElapsedMs, null, now)
            replaceRecordLocked(current) { it.copy(outcome = outcome) }
            entries.firstOrNull { it.id == callId }?.let { entry ->
                if (entry.state != Call.STATE_DISCONNECTED) {
                    entry.session = entry.session.copy(
                        disconnectAttemptInFlight = false,
                        disconnectFailedMessage = "Telecom did not confirm call end. Please hang up manually.",
                        state = mapTelecomToSessionState(entry.state),
                    )
                }
            }
            CallStateLogger.log("DISCONNECT", "TIMEOUT after ${DISCONNECT_TIMEOUT_MS}ms on #$callId -> $outcome")
            changed = true
        }
        if (changed) publish()
    }

    private fun markTestEndedLocked(entry: Entry, via: String) {
        val now = SystemClock.elapsedRealtime()
        val pending = records.firstOrNull {
            it.callId == entry.id && it.outcome == DisconnectOutcome.PENDING && it.endedAtElapsedMs == null
        } ?: return
        val outcome = evaluateDisconnect(pending.requestedAtElapsedMs, now, now)
        CallStateLogger.log(
            "DISCONNECT",
            "Telecom confirmed end via $via ${now - pending.requestedAtElapsedMs}ms after request -> $outcome",
        )
        replaceRecordLocked(pending) { it.copy(endedAtElapsedMs = now, outcome = outcome) }
    }

    private fun replaceRecordLocked(target: TestRecord, transform: (TestRecord) -> TestRecord) {
        records = records.map { if (it == target) transform(it) else it }
    }

    private fun primaryEntryLocked(): Entry? {
        val order = listOf(
            Call.STATE_ACTIVE,
            Call.STATE_SELECT_PHONE_ACCOUNT,
            Call.STATE_RINGING,
            Call.STATE_DIALING,
            Call.STATE_CONNECTING,
            Call.STATE_HOLDING,
        )
        return order.firstNotNullOfOrNull { s -> entries.firstOrNull { it.state == s } } ?: entries.firstOrNull()
    }

    private fun findLocked(call: Call): Entry? = entries.firstOrNull { it.call === call }

    @Suppress("DEPRECATION")
    private fun stateOf(call: Call): Int = call.state

    private fun isConferenceCall(call: Call): Boolean = try {
        call.details?.hasProperty(Call.Details.PROPERTY_CONFERENCE) == true
    } catch (_: Exception) {
        false
    }

    private fun hasCapability(call: Call, capability: Int): Boolean = try {
        call.details?.can(capability) == true
    } catch (_: Exception) {
        false
    }

    private fun publish() {
        val snapshot = synchronized(stateLock) {
            StoreState(
                calls = entries.map { entry ->
                    val confableIds = try {
                        entry.call.conferenceableCalls.mapNotNull { c -> findLocked(c)?.id }
                    } catch (_: Exception) {
                        emptyList()
                    }
                    val childCount = try {
                        entry.call.children.size
                    } catch (_: Exception) {
                        0
                    }
                    CallView(
                        id = entry.id,
                        callIdKey = entry.callIdKey,
                        state = entry.state,
                        direction = entry.direction,
                        activeSinceElapsedMs = entry.activeSinceElapsedMs,
                        phoneNumber = entry.phoneNumber,
                        session = entry.session,
                        isEmergency = entry.isEmergency,
                        simAccountLabel = entry.simAccountLabel,
                        perCallProtectionDisabled = entry.perCallProtectionDisabled,
                        canHold = hasCapability(entry.call, Call.Details.CAPABILITY_HOLD),
                        canRespondViaText = hasCapability(entry.call, Call.Details.CAPABILITY_RESPOND_VIA_TEXT),
                        isConference = isConferenceCall(entry.call),
                        canMergeConference = hasCapability(entry.call, Call.Details.CAPABILITY_MERGE_CONFERENCE),
                        canSeparateFromConference = hasCapability(entry.call, Call.Details.CAPABILITY_SEPARATE_FROM_CONFERENCE),
                        conferenceableCallIds = confableIds,
                        childCallCount = childCount,
                    )
                },
                records = records,
                roleLost = roleLost,
                pendingAccountCallId = pendingAccountCallId,
                availableAccounts = availableAccounts,
                isCallUiVisible = isCallUiVisible,
                canPostPresenceAlert = canPostPresenceAlert,
            )
        }
        _state.value = snapshot
    }
}
