package com.example.callguard

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * InCallService: receives Telecom call lifecycle, observes ActiveCallStore sessions
 * to drive fail-safe background presence notifications, checks Android 14 FSI access,
 * and handles Dual-SIM account listing without silently picking the first SIM.
 */
class POCInCallService : InCallService() {

    private val callbacks = HashMap<Call, Call.Callback>()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var lastAlertSessionId: String? = null
    private var lastAlertConfirmationId: String? = null
    private var lastNotificationSignature: String? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        CallPolicyRepository.init(this)
        CallHistoryRepository.init(this)
        CallVibrator.init(this)
        ensureChannel()
        ActiveCallStore.updateDialerRoleHeld(DialerRoleManager(this).isDialerRoleHeld())
        ActiveCallStore.updateAlertCapability(canPostPresenceNotification())

        serviceScope.launch {
            CallPolicyRepository.policyFlow.collect { policy ->
                ActiveCallStore.onPolicyChanged(policy)
            }
        }
        serviceScope.launch {
            ActiveCallStore.state.collect { storeState ->
                // Keep capability fresh on every state emit (user could revoke permissions mid-call).
                val canPost = canPostPresenceNotification()
                if (storeState.canPostPresenceAlert != canPost) {
                    ActiveCallStore.updateAlertCapability(canPost)
                }
                refreshNotification(storeState)
            }
        }
        CallStateLogger.log("SERVICE", "POCInCallService created")
    }

    override fun onDestroy() {
        CallStateLogger.log("SERVICE", "POCInCallService destroyed")
        serviceScope.cancel()
        ActiveCallStore.cleanup()
        CallVibrator.stop()
        NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID)
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        val isSpeaker = audioState?.route == CallAudioState.ROUTE_SPEAKER
        ActiveCallStore.updateSpeakerState(isSpeaker)
        CallStateLogger.debug("AUDIO", "Audio route changed: isSpeaker=$isSpeaker")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val callId = intent?.getIntExtra(EXTRA_CALL_ID, -1)?.takeIf { it >= 0 }
        val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID)
        val confirmationId = intent?.getStringExtra(EXTRA_CONFIRMATION_ID)

        when (intent?.action) {
            ACTION_ANSWER -> ActiveCallStore.answer(callId)
            ACTION_REJECT -> ActiveCallStore.reject(callId)
            ACTION_SNOOZE -> ActiveCallStore.snooze(
                callId = callId,
                sessionId = sessionId,
                confirmationId = confirmationId,
            )
            ACTION_DISCONNECT -> ActiveCallStore.disconnectCall(callId, TerminationReason.USER_ENDED)
        }
        return START_NOT_STICKY
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val roleHeld = DialerRoleManager(this).isDialerRoleHeld()
        val simLabel = resolveSelectedSimLabel(call)

        val callback = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                val updatedSimLabel = resolveSelectedSimLabel(call)
                ActiveCallStore.onStateChanged(call, state, updatedSimLabel)
                maybeHandlePhoneAccountSelection(call, state)
            }
        }
        callbacks[call] = callback
        call.registerCallback(callback)

        ActiveCallStore.onCallAdded(call, simAccountLabel = simLabel, isRoleHeld = roleHeld)
        maybeHandlePhoneAccountSelection(call, stateOf(call))
        launchCallUi()
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        callbacks.remove(call)?.let { call.unregisterCallback(it) }
        ActiveCallStore.onCallRemoved(call)
    }

    private fun launchCallUi() {
        try {
            val intent = Intent(this, CallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        } catch (e: Exception) {
            CallStateLogger.debug("SERVICE", "Could not start CallActivity directly: ${e.javaClass.simpleName}")
        }
    }

    @Suppress("DEPRECATION")
    private fun stateOf(call: Call): Int = call.state

    /**
     * Dual-SIM handling:
     * - Respects platform-selected SIM if Telecom already chose one.
     * - Auto-selects only when exactly ONE enabled account exists.
     * - Otherwise exposes all accounts to CallActivity so the user explicitly chooses SIM 1 / SIM 2.
     */
    private fun maybeHandlePhoneAccountSelection(call: Call, state: Int) {
        if (state != Call.STATE_SELECT_PHONE_ACCOUNT) return
        try {
            val telecom = getSystemService(TelecomManager::class.java) ?: return
            val handles = telecom.callCapablePhoneAccounts
            if (handles.isEmpty()) {
                CallStateLogger.log("SIM", "No call-capable phone accounts available")
                return
            }

            val options = handles.mapIndexed { idx, handle ->
                val account = try {
                    telecom.getPhoneAccount(handle)
                } catch (_: SecurityException) {
                    null
                }
                val label = account?.label?.toString()?.takeIf { it.isNotBlank() } ?: "SIM ${idx + 1}"
                val subText = account?.shortDescription?.toString()?.takeIf { it.isNotBlank() }
                val isEnabled = account?.isEnabled ?: true
                PhoneAccountOption(
                    handle = handle,
                    label = label,
                    subText = subText,
                    isAvailable = isEnabled,
                )
            }

            val enabledOptions = options.filter { it.isAvailable }
            if (enabledOptions.size == 1) {
                CallStateLogger.log("SIM", "Single enabled SIM account; selecting automatically")
                call.phoneAccountSelected(enabledOptions.first().handle, false)
            } else {
                CallStateLogger.log("SIM", "Multiple SIM accounts (${options.size}); prompting user selection")
                ActiveCallStore.setPendingPhoneAccounts(call, options)
                launchCallUi()
            }
        } catch (e: SecurityException) {
            CallStateLogger.log("SIM", "Cannot list phone accounts: ${e.javaClass.simpleName}")
        }
    }

    private fun resolveSelectedSimLabel(call: Call): String? {
        val handle = call.details?.accountHandle ?: return null
        return try {
            val telecom = getSystemService(TelecomManager::class.java) ?: return null
            telecom.getPhoneAccount(handle)?.label?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    // ---- Notification Capability Checks & Rendering ---------------------------------------

    private fun canUseFullScreenIntent(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    }

    private fun canPostPresenceNotification(): Boolean {
        val nmCompat = NotificationManagerCompat.from(this)
        if (!nmCompat.areNotificationsEnabled()) return false
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        val channel = nm.getNotificationChannel(CHANNEL_ID) ?: return false
        return channel.importance >= NotificationManager.IMPORTANCE_HIGH
    }

    @SuppressLint("MissingPermission")
    private fun refreshNotification(storeState: StoreState) {
        val manager = NotificationManagerCompat.from(this)
        val primary = storeState.primary
        if (primary == null) {
            lastAlertSessionId = null
            lastAlertConfirmationId = null
            lastNotificationSignature = null
            manager.cancel(NOTIFICATION_ID)
            return
        }

        val session = primary.session
        val canPost = canPostPresenceNotification()
        if (!canPost) {
            CallStateLogger.debug("NOTIFY", "Notification unavailable (permission or channel blocked)")
            return
        }
        ensureChannel()

        val ringing = primary.state == Call.STATE_RINGING
        val isWarning = session.state == SessionState.WAITING_FOR_CONFIRMATION
        val signature = buildString {
            append(primary.id).append('|')
            append(primary.state).append('|')
            append(session.sessionId).append('|')
            append(session.state).append('|')
            append(session.confirmationId).append('|')
            append(session.confirmationRemainingSeconds).append('|')
            append(session.alertSuppressedNoSurface).append('|')
            append(session.protectionEnabled).append('|')
            append(storeState.roleLost)
        }
        if (signature == lastNotificationSignature) return
        lastNotificationSignature = signature

        val isFreshAlert = isWarning &&
            (lastAlertSessionId != session.sessionId || lastAlertConfirmationId != session.confirmationId)
        if (isWarning) {
            lastAlertSessionId = session.sessionId
            lastAlertConfirmationId = session.confirmationId
        } else {
            lastAlertSessionId = null
            lastAlertConfirmationId = null
        }

        val callIntent = Intent(this, CallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openCallUi = PendingIntent.getActivity(
            this,
            0,
            callIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val fsiAllowed = canUseFullScreenIntent()
        val displayCaller = PiiMasker.maskPhoneNumber(primary.phoneNumber)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setOnlyAlertOnce(!isFreshAlert)
            .setContentIntent(openCallUi)

        val reqBase = (session.sessionId.hashCode() and 0x0FFFFFFF)

        when {
            ringing -> {
                builder.setContentTitle("Incoming call")
                    .setContentText(displayCaller)
                    .addAction(
                        0,
                        "Answer",
                        serviceActionPendingIntent(
                            ACTION_ANSWER,
                            reqBase + 1,
                            primary.id,
                            session.sessionId,
                            null,
                        ),
                    )
                    .addAction(
                        0,
                        "Decline",
                        serviceActionPendingIntent(
                            ACTION_REJECT,
                            reqBase + 2,
                            primary.id,
                            session.sessionId,
                            null,
                        ),
                    )
                if (fsiAllowed) {
                    builder.setFullScreenIntent(openCallUi, true)
                }
            }
            isWarning -> {
                val remain = session.confirmationRemainingSeconds
                val contentText = if (session.alertSuppressedNoSurface) {
                    "Tap I'm Here to confirm presence (auto-end paused)"
                } else {
                    "Auto-disconnect in ${remain}s • Tap I'm Here to continue"
                }
                builder.setContentTitle("Are you still there?")
                    .setContentText(contentText)
                    .addAction(
                        0,
                        "I'm Here",
                        serviceActionPendingIntent(
                            ACTION_SNOOZE,
                            reqBase + 3,
                            primary.id,
                            session.sessionId,
                            session.confirmationId,
                        ),
                    )
                    .addAction(
                        0,
                        "End Call",
                        serviceActionPendingIntent(
                            ACTION_DISCONNECT,
                            reqBase + 4,
                            primary.id,
                            session.sessionId,
                            null,
                        ),
                    )
                if (fsiAllowed) {
                    builder.setFullScreenIntent(openCallUi, true)
                }
            }
            else -> {
                val statusText = when {
                    storeState.roleLost -> "Protection inactive (not default phone)"
                    primary.isEmergency -> "Emergency call • Protection disabled"
                    !session.protectionEnabled -> "Protection paused"
                    primary.state == Call.STATE_HOLDING -> "On hold • Timer paused"
                    session.state == SessionState.SNOOZED ->
                        "Snoozed • Check in ${session.secondsUntilNextCheck}s"
                    else -> "State: ${CallStateNames.state(primary.state)}"
                }
                builder.setContentTitle(displayCaller)
                    .setContentText(statusText)
                    .addAction(
                        0,
                        "End Call",
                        serviceActionPendingIntent(
                            ACTION_DISCONNECT,
                            reqBase + 5,
                            primary.id,
                            session.sessionId,
                            null,
                        ),
                    )
            }
        }

        try {
            manager.notify(NOTIFICATION_ID, builder.build())
        } catch (e: SecurityException) {
            ActiveCallStore.updateAlertCapability(false)
            CallStateLogger.log("NOTIFY", "Notification blocked by OS: ${e.javaClass.simpleName}")
        }
    }

    private fun serviceActionPendingIntent(
        action: String,
        requestCode: Int,
        callId: Int,
        sessionId: String,
        confirmationId: String?,
    ): PendingIntent {
        val intent = Intent(this, POCInCallService::class.java).apply {
            setAction(action)
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_SESSION_ID, sessionId)
            if (confirmationId != null) {
                putExtra(EXTRA_CONFIRMATION_ID, confirmationId)
            }
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "CallGuard Calls & Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Incoming calls and call duration presence alerts"
                enableVibration(true)
            }
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "poc_calls"
        const val NOTIFICATION_ID = 1001

        const val ACTION_ANSWER = "com.example.callguard.ACTION_ANSWER"
        const val ACTION_REJECT = "com.example.callguard.ACTION_REJECT"
        const val ACTION_SNOOZE = "com.example.callguard.ACTION_SNOOZE"
        const val ACTION_DISCONNECT = "com.example.callguard.ACTION_DISCONNECT"

        const val EXTRA_CALL_ID = "extra_call_id"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_CONFIRMATION_ID = "extra_confirmation_id"

        @Volatile
        var instance: POCInCallService? = null
            private set

        fun setSpeaker(enable: Boolean) {
            val s = instance
            if (s == null) {
                CallStateLogger.debug("AUDIO", "Cannot set speaker: InCallService instance is null")
                return
            }
            val route = if (enable) {
                CallAudioState.ROUTE_SPEAKER
            } else {
                CallAudioState.ROUTE_EARPIECE
            }
            s.setAudioRoute(route)
            CallStateLogger.debug("AUDIO", "Requested route=${if (enable) "SPEAKER" else "EARPIECE"}")
        }
    }
}
