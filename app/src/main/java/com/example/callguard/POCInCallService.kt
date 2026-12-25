package com.example.callguard

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.OutcomeReceiver
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.CallEndpointException
import android.telecom.InCallService
import android.telecom.TelecomManager
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * InCallService with:
 * - 4 independent notification channels (calls_incoming, calls_ongoing, calls_missed, calls_presence).
 * - API-compatible audio routing:
 *   - API 29-33: CallAudioState / setAudioRoute() / requestBluetoothAudio().
 *   - API 34+:   CallEndpoint / requestCallEndpointChange() using exact Telecom-provided instances.
 */
class POCInCallService : InCallService() {

    private val callbacks = HashMap<Call, Call.Callback>()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var lastAlertSessionId: String? = null
    private var lastAlertConfirmationId: String? = null
    private var lastCallNotifSignature: String? = null
    private var lastPresenceNotifSignature: String? = null

    // API 34+ endpoint cache (exact Telecom instances)
    private var api34Endpoints: List<CallEndpoint> = emptyList()
    private var api34ActiveEndpoint: CallEndpoint? = null
    private var currentMutedState: Boolean = false

    // API 29-33 Bluetooth device cache
    private var legacyBtDevices: Map<String, BluetoothDevice> = emptyMap()

    override fun onCreate() {
        super.onCreate()
        instance = this
        PhoneNumberNormalizer.init(this)
        CallPolicyRepository.init(this)
        AutoEndContactRepository.init(this)
        SimPreferenceRepository.init(this)
        CallHistoryRepository.init(this)
        CallVibrator.init(this)
        ensureChannels()
        ActiveCallStore.updateDialerRoleHeld(DialerRoleManager(this).isDialerRoleHeld())
        ActiveCallStore.updateAlertCapability(canPostPresenceNotification())

        serviceScope.launch {
            CallPolicyRepository.policyFlow.collect { policy ->
                ActiveCallStore.onPolicyChanged(policy)
            }
        }
        serviceScope.launch {
            AutoEndContactRepository.enabledNumbersFlow.collect {
                ActiveCallStore.onPolicyChanged(CallPolicyRepository.getPolicy())
            }
        }
        serviceScope.launch {
            ActiveCallStore.state.collect { storeState ->
                val canPost = canPostPresenceNotification()
                if (storeState.canPostPresenceAlert != canPost) {
                    ActiveCallStore.updateAlertCapability(canPost)
                }
                refreshNotifications(storeState)
            }
        }
        CallStateLogger.log("SERVICE", "POCInCallService created")
    }

    override fun onDestroy() {
        CallStateLogger.log("SERVICE", "POCInCallService destroyed")
        serviceScope.cancel()
        ActiveCallStore.cleanup()
        CallVibrator.stop()
        NotificationManagerCompat.from(this).apply {
            cancel(NOTIFICATION_ID_CALL)
            cancel(NOTIFICATION_ID_PRESENCE)
        }
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    // ---- Audio Routing: API 29-33 Legacy Callbacks ----------------------------------------

    @Suppress("DEPRECATION")
    override fun onCallAudioStateChanged(audioState: CallAudioState?) {
        super.onCallAudioStateChanged(audioState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // On API 34+, endpoint callbacks own audio routing & mute state.
            return
        }
        if (audioState == null) return
        currentMutedState = audioState.isMuted
        val activeRoute = audioState.route
        val mask = audioState.supportedRouteMask
        val options = mutableListOf<AudioOption>()

        if ((mask and CallAudioState.ROUTE_EARPIECE) != 0) {
            options.add(
                AudioOption(
                    id = "route_earpiece",
                    label = "Earpiece",
                    kind = AudioOutputKind.EARPIECE,
                    isActive = activeRoute == CallAudioState.ROUTE_EARPIECE,
                ),
            )
        }
        if ((mask and CallAudioState.ROUTE_SPEAKER) != 0) {
            options.add(
                AudioOption(
                    id = "route_speaker",
                    label = "Speaker",
                    kind = AudioOutputKind.SPEAKER,
                    isActive = activeRoute == CallAudioState.ROUTE_SPEAKER,
                ),
            )
        }
        if ((mask and CallAudioState.ROUTE_WIRED_HEADSET) != 0) {
            options.add(
                AudioOption(
                    id = "route_wired",
                    label = "Wired headset",
                    kind = AudioOutputKind.WIRED_HEADSET,
                    isActive = activeRoute == CallAudioState.ROUTE_WIRED_HEADSET,
                ),
            )
        }

        val btMap = LinkedHashMap<String, BluetoothDevice>()
        val btDevices = audioState.supportedBluetoothDevices.orEmpty()
        val activeBt = audioState.activeBluetoothDevice
        for (device in btDevices) {
            val addr = try {
                device.address
            } catch (_: SecurityException) {
                continue
            }
            btMap[addr] = device
            options.add(
                AudioOption(
                    id = "bt_$addr",
                    label = safeBluetoothName(device),
                    kind = AudioOutputKind.BLUETOOTH,
                    isActive = activeRoute == CallAudioState.ROUTE_BLUETOOTH &&
                        (activeBt == null || activeBt.address == addr),
                    bluetoothAddress = addr,
                ),
            )
        }
        legacyBtDevices = btMap

        ActiveCallStore.updateAudioRouting(
            AudioRoutingState(isMuted = currentMutedState, options = options),
        )
        CallStateLogger.debug("AUDIO", "Legacy audio state updated: route=$activeRoute muted=$currentMutedState")
    }

    // ---- Audio Routing: API 34+ CallEndpoint Callbacks ------------------------------------

    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            api34ActiveEndpoint = callEndpoint
            publishApi34Routing()
            CallStateLogger.debug("AUDIO", "Endpoint changed: type=${callEndpoint.endpointType}")
        }
    }

    override fun onAvailableCallEndpointsChanged(availableEndpoints: MutableList<CallEndpoint>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            api34Endpoints = availableEndpoints.toList()
            publishApi34Routing()
            CallStateLogger.debug("AUDIO", "Available endpoints updated: count=${api34Endpoints.size}")
        }
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        currentMutedState = isMuted
        ActiveCallStore.updateMuteOnly(isMuted)
        CallStateLogger.debug("AUDIO", "Mute state confirmed: muted=$isMuted")
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun publishApi34Routing() {
        val activeId = api34ActiveEndpoint?.identifier?.toString()
        val options = api34Endpoints.map { endpoint ->
            val kind = when (endpoint.endpointType) {
                CallEndpoint.TYPE_SPEAKER -> AudioOutputKind.SPEAKER
                CallEndpoint.TYPE_WIRED_HEADSET -> AudioOutputKind.WIRED_HEADSET
                CallEndpoint.TYPE_BLUETOOTH -> AudioOutputKind.BLUETOOTH
                else -> AudioOutputKind.EARPIECE
            }
            val label = endpoint.endpointName?.toString()?.takeIf { it.isNotBlank() }
                ?: when (kind) {
                    AudioOutputKind.SPEAKER -> "Speaker"
                    AudioOutputKind.WIRED_HEADSET -> "Wired headset"
                    AudioOutputKind.BLUETOOTH -> "Bluetooth"
                    AudioOutputKind.EARPIECE -> "Earpiece"
                }
            AudioOption(
                id = endpoint.identifier.toString(),
                label = label,
                kind = kind,
                isActive = activeId != null && endpoint.identifier.toString() == activeId,
            )
        }
        ActiveCallStore.updateAudioRouting(
            AudioRoutingState(isMuted = currentMutedState, options = options),
        )
    }

    private fun safeBluetoothName(device: BluetoothDevice): String {
        val canReadBt = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        if (!canReadBt) return "Bluetooth audio"
        return try {
            device.name?.takeIf { it.isNotBlank() } ?: "Bluetooth audio"
        } catch (_: SecurityException) {
            "Bluetooth audio"
        }
    }

    private fun applyAudioOptionInternal(option: AudioOption) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val endpoint = api34Endpoints.firstOrNull { it.identifier.toString() == option.id }
            if (endpoint == null) {
                CallStateLogger.debug("AUDIO", "Requested endpoint no longer available")
                return
            }
            requestCallEndpointChange(
                endpoint,
                mainExecutor,
                object : OutcomeReceiver<Void, CallEndpointException> {
                    override fun onResult(result: Void?) {
                        CallStateLogger.debug("AUDIO", "Endpoint change accepted")
                    }

                    override fun onError(error: CallEndpointException) {
                        CallStateLogger.debug("AUDIO", "Endpoint change rejected: code=${error.code}")
                    }
                },
            )
        } else {
            applyLegacyAudioOption(option)
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLegacyAudioOption(option: AudioOption) {
        when (option.kind) {
            AudioOutputKind.EARPIECE -> setAudioRoute(CallAudioState.ROUTE_EARPIECE)
            AudioOutputKind.SPEAKER -> setAudioRoute(CallAudioState.ROUTE_SPEAKER)
            AudioOutputKind.WIRED_HEADSET -> setAudioRoute(CallAudioState.ROUTE_WIRED_HEADSET)
            AudioOutputKind.BLUETOOTH -> {
                val device = option.bluetoothAddress?.let { legacyBtDevices[it] }
                if (device != null) {
                    requestBluetoothAudio(device)
                } else {
                    setAudioRoute(CallAudioState.ROUTE_BLUETOOTH)
                }
            }
        }
    }

    // ---- Service Commands & Call Lifecycle ------------------------------------------------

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
            ACTION_CALLBACK_MISSED -> {
                val number = intent.getStringExtra(EXTRA_PHONE_NUMBER)
                val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
                if (notifId >= 0) {
                    NotificationManagerCompat.from(this).cancel(notifId)
                }
                if (!number.isNullOrBlank()) {
                    val accounts = CallPlacementController.getAvailableAccounts(this)
                    val preferred = SimPreferenceRepository.resolveHandleForCall(
                        phoneNumber = number,
                        manualHandle = null,
                        deviceDefaultHandle = CallPlacementController.getDeviceDefaultAccount(this),
                        availableAccounts = accounts,
                    )
                    CallPlacementController.placeCall(this, number, preferred)
                }
            }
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

            override fun onDetailsChanged(call: Call, details: Call.Details) {
                val updatedSimLabel = resolveSelectedSimLabel(call)
                @Suppress("DEPRECATION")
                ActiveCallStore.onStateChanged(call, call.state, updatedSimLabel)
            }

            override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) {
                @Suppress("DEPRECATION")
                ActiveCallStore.onStateChanged(call, call.state, resolveSelectedSimLabel(call))
            }

            override fun onChildrenChanged(call: Call, children: MutableList<Call>) {
                @Suppress("DEPRECATION")
                ActiveCallStore.onStateChanged(call, call.state, resolveSelectedSimLabel(call))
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
        val savedRecord = ActiveCallStore.onCallRemoved(call)
        if (savedRecord != null &&
            savedRecord.callType == CallType.MISSED &&
            DialerRoleManager(this).isDialerRoleHeld()
        ) {
            postMissedCallNotification(savedRecord)
        }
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

    private fun maybeHandlePhoneAccountSelection(call: Call, state: Int) {
        if (state != Call.STATE_SELECT_PHONE_ACCOUNT) return
        try {
            val accounts = CallPlacementController.getAvailableAccounts(this)
            if (accounts.isEmpty()) {
                CallStateLogger.log("SIM", "No call-capable phone accounts available")
                return
            }
            val number = call.details?.handle?.schemeSpecificPart
            val preferred = SimPreferenceRepository.resolveHandleForCall(
                phoneNumber = number,
                manualHandle = null,
                deviceDefaultHandle = CallPlacementController.getDeviceDefaultAccount(this),
                availableAccounts = accounts,
            )
            if (preferred != null) {
                CallStateLogger.log("SIM", "Resolved preferred/default SIM account")
                call.phoneAccountSelected(preferred, false)
                return
            }
            val enabled = accounts.filter { it.isAvailable }
            if (enabled.size == 1) {
                CallStateLogger.log("SIM", "Single enabled SIM account; selecting automatically")
                call.phoneAccountSelected(enabled.first().handle, false)
            } else {
                CallStateLogger.log("SIM", "Multiple SIM accounts (${accounts.size}); prompting user")
                ActiveCallStore.setPendingPhoneAccounts(call, accounts)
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

    // ---- Notification Capability Checks & 4-Channel Rendering -----------------------------

    private fun canUseFullScreenIntent(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    }

    private fun canPostPresenceNotification(): Boolean {
        val nmCompat = NotificationManagerCompat.from(this)
        if (!nmCompat.areNotificationsEnabled()) return false
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        val channel = nm.getNotificationChannel(CHANNEL_PRESENCE) ?: return false
        return channel.importance >= NotificationManager.IMPORTANCE_HIGH
    }

    private fun canPostChannel(channelId: String): Boolean {
        val nmCompat = NotificationManagerCompat.from(this)
        if (!nmCompat.areNotificationsEnabled()) return false
        val nm = getSystemService(NotificationManager::class.java) ?: return false
        val channel = nm.getNotificationChannel(channelId) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    @SuppressLint("MissingPermission")
    private fun refreshNotifications(storeState: StoreState) {
        val manager = NotificationManagerCompat.from(this)
        val primary = storeState.primary
        if (primary == null) {
            lastAlertSessionId = null
            lastAlertConfirmationId = null
            lastCallNotifSignature = null
            lastPresenceNotifSignature = null
            manager.cancel(NOTIFICATION_ID_CALL)
            manager.cancel(NOTIFICATION_ID_PRESENCE)
            return
        }

        ensureChannels()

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
        val session = primary.session
        val reqBase = (session.sessionId.hashCode() and 0x0FFFFFFF)

        val waiting = storeState.waitingIncomingCall
        val ringingPrimary = primary.state == Call.STATE_RINGING
        val targetCallForIncoming = waiting ?: if (ringingPrimary) primary else null
        val callChannelId = if (targetCallForIncoming != null) CHANNEL_INCOMING else CHANNEL_ONGOING
        val callSig = "${primary.id}|${primary.state}|${waiting?.id}|${session.state}|${session.protectionEnabled}|${storeState.roleLost}|$callChannelId"

        if (canPostChannel(callChannelId) && callSig != lastCallNotifSignature) {
            lastCallNotifSignature = callSig
            val callBuilder = NotificationCompat.Builder(this, callChannelId)
                .setSmallIcon(R.drawable.ic_notification)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setOnlyAlertOnce(targetCallForIncoming == null)
                .setContentIntent(openCallUi)

            if (targetCallForIncoming != null) {
                val targetReqBase = (targetCallForIncoming.session.sessionId.hashCode() and 0x0FFFFFFF)
                val targetCaller = PiiMasker.maskPhoneNumber(targetCallForIncoming.phoneNumber)
                callBuilder.setPriority(NotificationCompat.PRIORITY_MAX)
                    .setContentTitle(if (waiting != null) "Incoming call waiting" else "Incoming call")
                    .setContentText(targetCaller)
                    .addAction(
                        0,
                        "Answer",
                        serviceActionPendingIntent(
                            ACTION_ANSWER,
                            targetReqBase + 1,
                            targetCallForIncoming.id,
                            targetCallForIncoming.session.sessionId,
                            null,
                        ),
                    )
                    .addAction(
                        0,
                        "Decline",
                        serviceActionPendingIntent(
                            ACTION_REJECT,
                            targetReqBase + 2,
                            targetCallForIncoming.id,
                            targetCallForIncoming.session.sessionId,
                            null,
                        ),
                    )
                if (fsiAllowed) {
                    callBuilder.setFullScreenIntent(openCallUi, true)
                }
            } else {
                val statusText = when {
                    storeState.roleLost -> "Protection inactive (not default phone)"
                    primary.isConference -> "Conference call (${primary.childCallCount}) • Timer paused"
                    primary.isEmergency -> "Emergency call • Protection disabled"
                    !session.protectionEnabled -> "Protection paused"
                    session.state == SessionState.SNOOZED ->
                        "Snoozed • Check in ${session.secondsUntilNextCheck}s"
                    else -> formatCallStateLabel(primary.state)
                }
                callBuilder.setPriority(NotificationCompat.PRIORITY_LOW)
                    .setContentTitle(if (primary.isConference) "Conference call" else displayCaller)
                    .setContentText(statusText)
                    .addAction(
                        0,
                        "End Call",
                        serviceActionPendingIntent(ACTION_DISCONNECT, reqBase + 5, primary.id, session.sessionId, null),
                    )
            }
            try {
                manager.notify(NOTIFICATION_ID_CALL, callBuilder.build())
            } catch (e: SecurityException) {
                CallStateLogger.debug("NOTIFY", "Call notification blocked: ${e.javaClass.simpleName}")
            }
        }

        // Dedicated Presence Confirmation Notification (calls_presence)
        val isWarning = session.state == SessionState.WAITING_FOR_CONFIRMATION
        if (!isWarning) {
            lastAlertSessionId = null
            lastAlertConfirmationId = null
            lastPresenceNotifSignature = null
            manager.cancel(NOTIFICATION_ID_PRESENCE)
            return
        }

        if (!canPostPresenceNotification()) {
            CallStateLogger.debug("NOTIFY", "calls_presence channel unavailable; auto-disconnect suppressed")
            return
        }

        val presenceSig = "${primary.id}|${session.sessionId}|${session.confirmationId}|${session.confirmationRemainingSeconds}|${session.alertSuppressedNoSurface}"
        if (presenceSig == lastPresenceNotifSignature) return
        lastPresenceNotifSignature = presenceSig

        val isFreshAlert = lastAlertSessionId != session.sessionId || lastAlertConfirmationId != session.confirmationId
        lastAlertSessionId = session.sessionId
        lastAlertConfirmationId = session.confirmationId

        val contentText = if (session.alertSuppressedNoSurface) {
            "Tap I'm Here to confirm (auto-end paused)"
        } else {
            "Auto-disconnect in ${session.confirmationRemainingSeconds}s • Tap I'm Here"
        }

        val presenceBuilder = NotificationCompat.Builder(this, CHANNEL_PRESENCE)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setOnlyAlertOnce(!isFreshAlert)
            .setContentTitle("Are you still there?")
            .setContentText(contentText)
            .setContentIntent(openCallUi)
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
            presenceBuilder.setFullScreenIntent(openCallUi, true)
        }

        try {
            manager.notify(NOTIFICATION_ID_PRESENCE, presenceBuilder.build())
        } catch (e: SecurityException) {
            ActiveCallStore.updateAlertCapability(false)
            CallStateLogger.log("NOTIFY", "Presence notification blocked: ${e.javaClass.simpleName}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun postMissedCallNotification(record: CallRecord) {
        if (!canPostChannel(CHANNEL_MISSED)) return
        ensureChannels()

        val notifId = NOTIFICATION_ID_MISSED_BASE + (record.callId.hashCode() and 0x0FFF)
        val openHome = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openHomePending = PendingIntent.getActivity(
            this,
            notifId,
            openHome,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val displayCaller = ContactHelper.getCachedContact(record.phoneNumber)?.name
            ?: record.phoneNumber

        val callbackIntent = Intent(this, POCInCallService::class.java).apply {
            action = ACTION_CALLBACK_MISSED
            putExtra(EXTRA_PHONE_NUMBER, record.phoneNumber)
            putExtra(EXTRA_NOTIFICATION_ID, notifId)
        }
        val callbackPending = PendingIntent.getService(
            this,
            notifId + 1,
            callbackIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val smsIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${record.phoneNumber}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val smsPending = PendingIntent.getActivity(
            this,
            notifId + 2,
            smsIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_MISSED)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Missed call")
            .setContentText(displayCaller)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openHomePending)
            .addAction(0, "Call Back", callbackPending)
            .addAction(0, "Message", smsPending)
            .build()

        try {
            NotificationManagerCompat.from(this).notify(notifId, notification)
        } catch (e: SecurityException) {
            CallStateLogger.debug("NOTIFY", "Missed call notification blocked: ${e.javaClass.simpleName}")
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

    private fun ensureChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return

        if (nm.getNotificationChannel(CHANNEL_INCOMING) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_INCOMING,
                    "Incoming Calls",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Alerts for incoming phone calls"
                    enableVibration(true)
                },
            )
        }
        if (nm.getNotificationChannel(CHANNEL_ONGOING) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ONGOING,
                    "Ongoing Call Status",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Silent status bar notification during active calls"
                    setSound(null, null)
                    enableVibration(false)
                },
            )
        }
        if (nm.getNotificationChannel(CHANNEL_MISSED) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_MISSED,
                    "Missed Calls",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Notifications for missed incoming calls"
                },
            )
        }
        if (nm.getNotificationChannel(CHANNEL_PRESENCE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PRESENCE,
                    "CallGuard Presence Alerts",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Confirmation prompts before automatic call disconnection"
                    enableVibration(true)
                },
            )
        }
    }

    companion object {
        const val CHANNEL_INCOMING = "calls_incoming"
        const val CHANNEL_ONGOING = "calls_ongoing"
        const val CHANNEL_MISSED = "calls_missed"
        const val CHANNEL_PRESENCE = "calls_presence"

        const val NOTIFICATION_ID_CALL = 1001
        const val NOTIFICATION_ID_PRESENCE = 1002
        const val NOTIFICATION_ID_MISSED_BASE = 2000

        const val ACTION_ANSWER = "com.example.callguard.ACTION_ANSWER"
        const val ACTION_REJECT = "com.example.callguard.ACTION_REJECT"
        const val ACTION_SNOOZE = "com.example.callguard.ACTION_SNOOZE"
        const val ACTION_DISCONNECT = "com.example.callguard.ACTION_DISCONNECT"
        const val ACTION_CALLBACK_MISSED = "com.example.callguard.ACTION_CALLBACK_MISSED"

        const val EXTRA_CALL_ID = "extra_call_id"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_CONFIRMATION_ID = "extra_confirmation_id"
        const val EXTRA_PHONE_NUMBER = "extra_phone_number"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

        @Volatile
        var instance: POCInCallService? = null
            private set

        fun canAddAnotherCall(): Boolean = try {
            instance?.canAddCall() == true
        } catch (_: Exception) {
            false
        }

        fun setMutedState(muted: Boolean) {
            val s = instance ?: return
            try {
                s.setMuted(muted)
                CallStateLogger.debug("AUDIO", "Requested mute=$muted")
            } catch (e: Exception) {
                CallStateLogger.debug("AUDIO", "setMuted failed: ${e.javaClass.simpleName}")
            }
        }

        fun selectAudioOption(option: AudioOption) {
            instance?.applyAudioOptionInternal(option)
        }

        @Suppress("DEPRECATION")
        fun setSpeaker(enable: Boolean) {
            val s = instance ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val targetType = if (enable) CallEndpoint.TYPE_SPEAKER else CallEndpoint.TYPE_EARPIECE
                val endpoint = s.api34Endpoints.firstOrNull { it.endpointType == targetType } ?: return
                s.applyAudioOptionInternal(
                    AudioOption(
                        id = endpoint.identifier.toString(),
                        label = if (enable) "Speaker" else "Earpiece",
                        kind = if (enable) AudioOutputKind.SPEAKER else AudioOutputKind.EARPIECE,
                        isActive = false,
                    ),
                )
            } else {
                val route = if (enable) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_EARPIECE
                s.setAudioRoute(route)
            }
        }
    }
}
