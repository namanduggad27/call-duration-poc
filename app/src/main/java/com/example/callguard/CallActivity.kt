package com.example.callguard

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.telecom.Call
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Incoming and Ongoing Call Screen (Phase 2B):
 * - Mute/Unmute, Hold/Resume, API 29-34 Audio Output / Bluetooth picker.
 * - Explicit callId Call Waiting (Hold & Answer, End & Answer, Decline, Quick SMS Reply).
 * - Add Call (with automatic restore-from-hold on cancel) and Conference merge/split safety.
 * - Quick SMS Reply gated by CAPABILITY_RESPOND_VIA_TEXT.
 * - Per-call duration monitoring, Dual-SIM picker, disconnect failure banners, recording guardrails.
 */
class CallActivity : AppCompatActivity() {

    private lateinit var tvCallStatusChip: TextView
    private lateinit var bannerSecondaryCall: LinearLayout
    private lateinit var tvSecondaryCallInfo: TextView
    private lateinit var btnSwapCalls: Button
    private lateinit var tvDisconnectFailure: TextView

    private lateinit var cardCallWaiting: LinearLayout
    private lateinit var tvCallWaitingTitle: TextView
    private lateinit var tvCallWaitingCaller: TextView
    private lateinit var btnWaitingDecline: Button
    private lateinit var btnWaitingHoldAnswer: Button
    private lateinit var btnWaitingEndAnswer: Button
    private lateinit var btnWaitingMessage: Button

    private lateinit var tvDirection: TextView
    private lateinit var ivAvatar: ImageView
    private lateinit var tvCallerName: TextView
    private lateinit var tvCallerNumber: TextView
    private lateinit var tvCallDuration: TextView
    private lateinit var tvRecordingBadge: TextView
    private lateinit var ivBackgroundPhoto: ImageView
    private lateinit var viewPhotoScrim: View

    private lateinit var cardPresenceAlert: LinearLayout
    private lateinit var tvPresenceCountdown: TextView
    private lateinit var btnSnooze: Button
    private lateinit var btnEndFromAlert: Button

    private lateinit var cardNextCheck: LinearLayout
    private lateinit var tvNextCheckPolicy: TextView
    private lateinit var tvNextCheckCountdown: TextView
    private lateinit var btnToggleCallProtection: Button

    private lateinit var layoutIncomingActions: LinearLayout
    private lateinit var btnIncomingAnswer: ImageButton
    private lateinit var btnIncomingReject: ImageButton
    private lateinit var layoutIncomingReply: LinearLayout
    private lateinit var btnIncomingReply: ImageButton

    private lateinit var layoutOngoingActions: LinearLayout
    private lateinit var btnMute: ImageButton
    private lateinit var tvMuteLabel: TextView
    private lateinit var btnSpeaker: ImageButton
    private lateinit var tvSpeakerLabel: TextView
    private lateinit var btnInCallKeypad: ImageButton
    private lateinit var tvKeypadLabel: TextView
    private lateinit var btnHold: ImageButton
    private lateinit var tvHoldLabel: TextView
    private lateinit var btnAddOrMerge: ImageButton
    private lateinit var tvAddOrMergeLabel: TextView
    private lateinit var btnRecord: ImageButton
    private lateinit var tvRecordLabel: TextView
    private lateinit var btnOngoingEndCall: ImageButton

    private lateinit var layoutInCallDialpad: LinearLayout
    private lateinit var btnHideInCallDialpad: Button
    private lateinit var tvDtmfDisplay: TextView

    private lateinit var tvTogglePocSection: TextView
    private lateinit var layoutPocSection: LinearLayout
    private lateinit var btnPocDisconnect: Button
    private lateinit var tvPocResult: TextView
    private lateinit var btnPocRemoteYes: Button
    private lateinit var btnPocRemoteNo: Button

    private var pocSectionExpanded = false
    private val dtmfSequence = StringBuilder()
    private var simDialog: AlertDialog? = null
    private var simDialogCallId: Int? = null
    private var contactLookupJob: Job? = null
    private var lastLookedUpNumber: String? = null
    private var endCloseScheduled = false
    private var addCallInFlight = false

    private val recordAudioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startRecordingSafely()
            } else {
                Toast.makeText(this, "Microphone permission required for recording", Toast.LENGTH_LONG).show()
            }
        }

    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            showAudioOutputDialog(ActiveCallStore.audioRouting.value)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContentView(R.layout.activity_call)

        bindViews()
        setupClicks()
        setupDtmfDialpad()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ActiveCallStore.state.collect { render(it) }
                }
                launch {
                    ActiveCallStore.audioRouting.collect { renderAudioState(it) }
                }
                launch {
                    CallRecorder.isRecording.collect { renderRecordingState(it) }
                }
                launch {
                    while (true) {
                        renderTimers(ActiveCallStore.state.value)
                        delay(1000L)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ActiveCallStore.setCallUiVisible(true)
    }

    override fun onStop() {
        ActiveCallStore.setCallUiVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        simDialog?.dismiss()
        simDialog = null
        contactLookupJob?.cancel()
        super.onDestroy()
    }

    private fun bindViews() {
        tvCallStatusChip = findViewById(R.id.tvCallStatusChip)
        bannerSecondaryCall = findViewById(R.id.bannerSecondaryCall)
        tvSecondaryCallInfo = findViewById(R.id.tvSecondaryCallInfo)
        btnSwapCalls = findViewById(R.id.btnSwapCalls)
        tvDisconnectFailure = findViewById(R.id.tvDisconnectFailure)

        cardCallWaiting = findViewById(R.id.cardCallWaiting)
        tvCallWaitingTitle = findViewById(R.id.tvCallWaitingTitle)
        tvCallWaitingCaller = findViewById(R.id.tvCallWaitingCaller)
        btnWaitingDecline = findViewById(R.id.btnWaitingDecline)
        btnWaitingHoldAnswer = findViewById(R.id.btnWaitingHoldAnswer)
        btnWaitingEndAnswer = findViewById(R.id.btnWaitingEndAnswer)
        btnWaitingMessage = findViewById(R.id.btnWaitingMessage)

        tvDirection = findViewById(R.id.tvDirection)
        ivAvatar = findViewById(R.id.ivAvatar)
        tvCallerName = findViewById(R.id.tvCallerName)
        tvCallerNumber = findViewById(R.id.tvCallerNumber)
        tvCallDuration = findViewById(R.id.tvCallDuration)
        tvRecordingBadge = findViewById(R.id.tvRecordingBadge)
        ivBackgroundPhoto = findViewById(R.id.ivBackgroundPhoto)
        viewPhotoScrim = findViewById(R.id.viewPhotoScrim)

        cardPresenceAlert = findViewById(R.id.cardPresenceAlert)
        tvPresenceCountdown = findViewById(R.id.tvPresenceCountdown)
        btnSnooze = findViewById(R.id.btnSnooze)
        btnEndFromAlert = findViewById(R.id.btnEndFromAlert)

        cardNextCheck = findViewById(R.id.cardNextCheck)
        tvNextCheckPolicy = findViewById(R.id.tvNextCheckPolicy)
        tvNextCheckCountdown = findViewById(R.id.tvNextCheckCountdown)
        btnToggleCallProtection = findViewById(R.id.btnToggleCallProtection)

        layoutIncomingActions = findViewById(R.id.layoutIncomingActions)
        btnIncomingAnswer = findViewById(R.id.btnIncomingAnswer)
        btnIncomingReject = findViewById(R.id.btnIncomingReject)
        layoutIncomingReply = findViewById(R.id.layoutIncomingReply)
        btnIncomingReply = findViewById(R.id.btnIncomingReply)

        layoutOngoingActions = findViewById(R.id.layoutOngoingActions)
        btnMute = findViewById(R.id.btnMute)
        tvMuteLabel = findViewById(R.id.tvMuteLabel)
        btnSpeaker = findViewById(R.id.btnSpeaker)
        tvSpeakerLabel = findViewById(R.id.tvSpeakerLabel)
        btnInCallKeypad = findViewById(R.id.btnInCallKeypad)
        tvKeypadLabel = findViewById(R.id.tvKeypadLabel)
        btnHold = findViewById(R.id.btnHold)
        tvHoldLabel = findViewById(R.id.tvHoldLabel)
        btnAddOrMerge = findViewById(R.id.btnAddOrMerge)
        tvAddOrMergeLabel = findViewById(R.id.tvAddOrMergeLabel)
        btnRecord = findViewById(R.id.btnRecord)
        tvRecordLabel = findViewById(R.id.tvRecordLabel)
        btnOngoingEndCall = findViewById(R.id.btnOngoingEndCall)

        layoutInCallDialpad = findViewById(R.id.layoutInCallDialpad)
        btnHideInCallDialpad = findViewById(R.id.btnHideInCallDialpad)
        tvDtmfDisplay = findViewById(R.id.tvDtmfDisplay)

        tvTogglePocSection = findViewById(R.id.tvTogglePocSection)
        layoutPocSection = findViewById(R.id.layoutPocSection)
        btnPocDisconnect = findViewById(R.id.btnPocDisconnect)
        tvPocResult = findViewById(R.id.tvPocResult)
        btnPocRemoteYes = findViewById(R.id.btnPocRemoteYes)
        btnPocRemoteNo = findViewById(R.id.btnPocRemoteNo)
    }

    private fun setupClicks() {
        btnIncomingAnswer.setOnClickListener {
            ActiveCallStore.answer(ActiveCallStore.state.value.primary?.id)
        }
        btnIncomingReject.setOnClickListener {
            ActiveCallStore.reject(ActiveCallStore.state.value.primary?.id)
        }
        btnIncomingReply.setOnClickListener {
            ActiveCallStore.state.value.primary?.let { showQuickSmsDialog(it) }
        }

        // Call waiting explicit-callId actions
        btnWaitingDecline.setOnClickListener {
            ActiveCallStore.state.value.waitingIncomingCall?.let { ActiveCallStore.reject(it.id) }
        }
        btnWaitingHoldAnswer.setOnClickListener {
            val st = ActiveCallStore.state.value
            val active = st.primary ?: return@setOnClickListener
            val waiting = st.waitingIncomingCall ?: return@setOnClickListener
            ActiveCallStore.holdAndAnswer(active.id, waiting.id)
        }
        btnWaitingEndAnswer.setOnClickListener {
            val st = ActiveCallStore.state.value
            val active = st.primary ?: return@setOnClickListener
            val waiting = st.waitingIncomingCall ?: return@setOnClickListener
            ActiveCallStore.endAndAnswer(active.id, waiting.id)
        }
        btnWaitingMessage.setOnClickListener {
            ActiveCallStore.state.value.waitingIncomingCall?.let { showQuickSmsDialog(it) }
        }

        btnOngoingEndCall.setOnClickListener {
            val primary = ActiveCallStore.state.value.primary
            primary?.let { CallRecorder.stopRecordingForCall(it.callIdKey) }
            ActiveCallStore.disconnectCall(primary?.id, TerminationReason.USER_ENDED)
        }
        btnSnooze.setOnClickListener {
            val primary = ActiveCallStore.state.value.primary ?: return@setOnClickListener
            val res = ActiveCallStore.snooze(
                callId = primary.id,
                sessionId = primary.session.sessionId,
                confirmationId = primary.session.confirmationId,
            )
            if (res != SnoozeResult.ACCEPTED) {
                Toast.makeText(this, "Confirmation no longer active", Toast.LENGTH_SHORT).show()
            }
        }
        btnEndFromAlert.setOnClickListener {
            val primary = ActiveCallStore.state.value.primary
            primary?.let { CallRecorder.stopRecordingForCall(it.callIdKey) }
            ActiveCallStore.disconnectCall(primary?.id, TerminationReason.USER_ENDED)
        }

        btnSwapCalls.setOnClickListener { ActiveCallStore.swapCalls() }

        btnToggleCallProtection.setOnClickListener {
            val primary = ActiveCallStore.state.value.primary ?: return@setOnClickListener
            if (primary.isEmergency) {
                Toast.makeText(this, "Emergency calls are always excluded", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (primary.isConference) {
                Toast.makeText(this, "Protection is paused during conference calls", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            ActiveCallStore.setCallProtectionEnabled(primary.id, primary.perCallProtectionDisabled)
        }

        btnMute.setOnClickListener { ActiveCallStore.toggleMute() }

        btnSpeaker.setOnClickListener {
            val routing = ActiveCallStore.audioRouting.value
            if (routing.hasMultipleOutputs) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    routing.options.any { it.kind == AudioOutputKind.BLUETOOTH } &&
                    ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    showAudioOutputDialog(routing)
                }
            } else {
                ActiveCallStore.toggleSpeaker()
            }
        }

        btnHold.setOnClickListener {
            val primary = ActiveCallStore.state.value.primary ?: return@setOnClickListener
            if (primary.state != Call.STATE_HOLDING && !primary.canHold) {
                Toast.makeText(this, "Hold is not supported for this call", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            ActiveCallStore.toggleHold(primary.id)
        }

        btnAddOrMerge.setOnClickListener {
            handleAddOrMergeClick(ActiveCallStore.state.value)
        }

        btnInCallKeypad.setOnClickListener {
            val showing = layoutInCallDialpad.visibility == View.VISIBLE
            layoutInCallDialpad.visibility = if (showing) View.GONE else View.VISIBLE
        }
        btnHideInCallDialpad.setOnClickListener { layoutInCallDialpad.visibility = View.GONE }

        btnRecord.setOnClickListener { toggleCallRecording() }

        tvTogglePocSection.setOnClickListener {
            pocSectionExpanded = !pocSectionExpanded
            layoutPocSection.visibility = if (pocSectionExpanded) View.VISIBLE else View.GONE
            tvTogglePocSection.text = if (pocSectionExpanded) {
                "POC Verification Controls ▲"
            } else {
                "POC Verification Controls ▼"
            }
        }

        btnPocDisconnect.setOnClickListener {
            val primary = ActiveCallStore.state.value.primary
            primary?.let { CallRecorder.stopRecordingForCall(it.callIdKey) }
            ActiveCallStore.disconnectCall(primary?.id, TerminationReason.USER_ENDED)
        }
        btnPocRemoteYes.setOnClickListener { ActiveCallStore.setRemoteResult(true) }
        btnPocRemoteNo.setOnClickListener { ActiveCallStore.setRemoteResult(false) }
    }

    private fun handleAddOrMergeClick(storeState: StoreState) {
        val primary = storeState.primary ?: return
        // 1. Existing conference supporting mergeConference()
        if (primary.canMergeConference) {
            ActiveCallStore.mergeConference(primary.id)
            return
        }
        // 2. Two conferenceable calls -> call.conference(otherCall)
        val confPartnerId = primary.conferenceableCallIds.firstOrNull()
        if (confPartnerId != null) {
            ActiveCallStore.combineConference(primary.id, confPartnerId)
            return
        }
        // 3. Otherwise offer Add Call (checked strictly via InCallService.canAddCall() + guards)
        val canAdd = canOfferAddCall(
            telecomCanAddCall = POCInCallService.canAddAnotherCall(),
            activeCallState = primary.state,
            hasHoldCapability = primary.canHold,
            totalCallCount = storeState.calls.size,
            isEmergencyCall = primary.isEmergency,
            hasPendingPlacement = addCallInFlight,
        )
        if (!canAdd) {
            Toast.makeText(this, "Cannot add another call right now", Toast.LENGTH_SHORT).show()
            return
        }
        showAddCallDialog(primary)
    }

    private fun showAddCallDialog(activeCall: CallView) {
        val wasActive = activeCall.state == Call.STATE_ACTIVE
        if (wasActive) {
            ActiveCallStore.holdCall(activeCall.id)
        }

        val input = EditText(this).apply {
            hint = "Enter phone number"
            inputType = InputType.TYPE_CLASS_PHONE
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("Add call")
            .setView(input)
            .setPositiveButton("Call") { _, _ ->
                val num = input.text.toString().trim()
                if (num.isEmpty()) {
                    if (wasActive) ActiveCallStore.restoreHeldCall(activeCall.id)
                    return@setPositiveButton
                }
                addCallInFlight = true
                val res = CallPlacementController.placeCall(this, num)
                addCallInFlight = false
                if (res !is PlacementResult.HandedOffToTelecom) {
                    Toast.makeText(this, "Could not add call", Toast.LENGTH_SHORT).show()
                    if (wasActive) ActiveCallStore.restoreHeldCall(activeCall.id)
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                // Restore previously active call if user cancelled Add Call.
                if (wasActive) ActiveCallStore.restoreHeldCall(activeCall.id)
            }
            .setOnCancelListener {
                if (wasActive) ActiveCallStore.restoreHeldCall(activeCall.id)
            }
            .show()
    }

    private fun showAudioOutputDialog(routing: AudioRoutingState) {
        if (routing.options.isEmpty()) {
            ActiveCallStore.toggleSpeaker()
            return
        }
        val labels = routing.options.map { opt ->
            if (opt.isActive) "${opt.label} (Active)" else opt.label
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Audio output")
            .setItems(labels) { _, which ->
                val selected = routing.options.getOrNull(which) ?: return@setItems
                ActiveCallStore.selectAudioOption(selected)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showQuickSmsDialog(ringingCall: CallView) {
        val number = ringingCall.phoneNumber
        val canRejectViaText = canQuickReplyViaText(
            ringingCall.state,
            ringingCall.canRespondViaText,
            number,
        )
        if (!canRejectViaText || number.isNullOrBlank()) {
            Toast.makeText(this, "Quick reply is not available for this call", Toast.LENGTH_SHORT).show()
            return
        }
        val replies = arrayOf(
            "Can't talk right now.",
            "I'll call you back soon.",
            "In a meeting — please text.",
            "Custom message…",
        )
        AlertDialog.Builder(this)
            .setTitle("Reply with message")
            .setItems(replies) { _, which ->
                if (which == replies.lastIndex) {
                    showCustomSmsDialog(ringingCall.id, number)
                } else {
                    sendQuickReplyOrFallback(ringingCall.id, number, replies[which])
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showCustomSmsDialog(callId: Int, number: String) {
        val input = EditText(this).apply {
            hint = "Write a quick reply…"
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("Custom reply")
            .setView(input)
            .setPositiveButton("Send") { _, _ ->
                val msg = input.text.toString().trim()
                if (msg.isNotEmpty()) {
                    sendQuickReplyOrFallback(callId, number, msg)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun sendQuickReplyOrFallback(callId: Int, number: String, message: String) {
        val accepted = ActiveCallStore.rejectWithMessage(callId, message)
        if (!accepted) {
            // Fallback opens SMS composer — never claim "Message sent".
            try {
                val sms = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number")).apply {
                    putExtra("sms_body", message)
                }
                startActivity(sms)
                Toast.makeText(this, "Opened SMS app to send reply", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, "Unable to open SMS app", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupDtmfDialpad() {
        fun sendDtmf(c: Char) {
            ActiveCallStore.playDtmf(c)
            dtmfSequence.append(c)
            tvDtmfDisplay.text = dtmfSequence.toString()
        }

        findViewById<Button>(R.id.btnDtmf1).setOnClickListener { sendDtmf('1') }
        findViewById<Button>(R.id.btnDtmf2).setOnClickListener { sendDtmf('2') }
        findViewById<Button>(R.id.btnDtmf3).setOnClickListener { sendDtmf('3') }
        findViewById<Button>(R.id.btnDtmf4).setOnClickListener { sendDtmf('4') }
        findViewById<Button>(R.id.btnDtmf5).setOnClickListener { sendDtmf('5') }
        findViewById<Button>(R.id.btnDtmf6).setOnClickListener { sendDtmf('6') }
        findViewById<Button>(R.id.btnDtmf7).setOnClickListener { sendDtmf('7') }
        findViewById<Button>(R.id.btnDtmf8).setOnClickListener { sendDtmf('8') }
        findViewById<Button>(R.id.btnDtmf9).setOnClickListener { sendDtmf('9') }
        findViewById<Button>(R.id.btnDtmfStar).setOnClickListener { sendDtmf('*') }
        findViewById<Button>(R.id.btnDtmf0).setOnClickListener { sendDtmf('0') }
        findViewById<Button>(R.id.btnDtmfHash).setOnClickListener { sendDtmf('#') }
    }

    private fun toggleCallRecording() {
        if (CallRecorder.isRecording.value) {
            val file = CallRecorder.stopRecording()
            if (file != null) {
                Toast.makeText(this, "Recording saved: ${file.name}", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Recording stopped", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val prefs = getSharedPreferences("callguard_ui_prefs", Context.MODE_PRIVATE)
        val acknowledged = prefs.getBoolean("recording_notice_ack", false)
        if (!acknowledged) {
            AlertDialog.Builder(this)
                .setTitle("Call recording limitation")
                .setMessage(
                    "Android restricts direct capture of cellular call audio for third-party apps. " +
                        "Recordings may capture only microphone audio, be silent, or fail depending on your device.",
                )
                .setPositiveButton("Continue") { _, _ ->
                    prefs.edit().putBoolean("recording_notice_ack", true).apply()
                    requestOrStartRecording()
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            requestOrStartRecording()
        }
    }

    private fun requestOrStartRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            startRecordingSafely()
        }
    }

    private fun startRecordingSafely() {
        val callIdKey = ActiveCallStore.state.value.primary?.callIdKey
        val ok = CallRecorder.startRecording(this, callIdKey)
        if (ok) {
            Toast.makeText(this, "Recording started", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Unable to start recording on this device", Toast.LENGTH_LONG).show()
        }
    }

    private fun renderAudioState(routing: AudioRoutingState) {
        // Mute button (updated strictly from Telecom-confirmed state)
        if (routing.isMuted) {
            btnMute.setImageResource(R.drawable.ic_mic_off)
            btnMute.setBackgroundResource(R.drawable.bg_in_call_action_active)
            btnMute.setColorFilter(ContextCompat.getColor(this, R.color.cg_on_primary))
            tvMuteLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
            tvMuteLabel.text = "Muted"
        } else {
            btnMute.setImageResource(R.drawable.ic_mic)
            btnMute.setBackgroundResource(R.drawable.bg_in_call_action)
            btnMute.setColorFilter(ContextCompat.getColor(this, R.color.cg_text_secondary))
            tvMuteLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_text_secondary))
            tvMuteLabel.text = "Mute"
        }

        // Audio Output / Speaker / Bluetooth button
        val active = routing.activeOption
        when (active?.kind) {
            AudioOutputKind.BLUETOOTH -> {
                btnSpeaker.setImageResource(R.drawable.ic_bluetooth)
                btnSpeaker.setBackgroundResource(R.drawable.bg_in_call_action_active)
                btnSpeaker.setColorFilter(ContextCompat.getColor(this, R.color.cg_on_primary))
                tvSpeakerLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
                tvSpeakerLabel.text = "Bluetooth"
            }
            AudioOutputKind.SPEAKER -> {
                btnSpeaker.setImageResource(R.drawable.ic_speaker)
                btnSpeaker.setBackgroundResource(R.drawable.bg_in_call_action_active)
                btnSpeaker.setColorFilter(ContextCompat.getColor(this, R.color.cg_on_primary))
                tvSpeakerLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
                tvSpeakerLabel.text = "Speaker"
            }
            else -> {
                btnSpeaker.setImageResource(R.drawable.ic_speaker)
                btnSpeaker.setBackgroundResource(R.drawable.bg_in_call_action)
                btnSpeaker.setColorFilter(ContextCompat.getColor(this, R.color.cg_text_secondary))
                tvSpeakerLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_text_secondary))
                tvSpeakerLabel.text = if (routing.hasMultipleOutputs) "Audio" else "Speaker"
            }
        }
    }

    private fun renderRecordingState(isRecording: Boolean) {
        if (isRecording) {
            btnRecord.setBackgroundResource(R.drawable.bg_in_call_action_record_active)
            btnRecord.setColorFilter(ContextCompat.getColor(this, R.color.cg_on_primary))
            tvRecordLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_missed_call))
            tvRecordLabel.text = "Recording"
            tvRecordingBadge.visibility = View.VISIBLE
        } else {
            btnRecord.setBackgroundResource(R.drawable.bg_in_call_action)
            btnRecord.setColorFilter(ContextCompat.getColor(this, R.color.cg_text_secondary))
            tvRecordLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_text_secondary))
            tvRecordLabel.text = "Record"
            tvRecordingBadge.visibility = View.GONE
        }
    }

    private fun render(storeState: StoreState) {
        maybeShowSimPicker(storeState)

        val primary = storeState.primary
        if (primary == null) {
            tvCallStatusChip.text = "CALL ENDED"
            tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip)
            tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
            bannerSecondaryCall.visibility = View.GONE
            cardCallWaiting.visibility = View.GONE
            tvDisconnectFailure.visibility = View.GONE
            tvDirection.text = "Call ended"
            ivBackgroundPhoto.visibility = View.GONE
            viewPhotoScrim.visibility = View.GONE
            resetAvatarToDefault()
            layoutIncomingActions.visibility = View.GONE
            layoutOngoingActions.visibility = View.GONE
            layoutInCallDialpad.visibility = View.GONE
            cardPresenceAlert.visibility = View.GONE
            cardNextCheck.visibility = View.GONE
            if (!endCloseScheduled) {
                endCloseScheduled = true
                lifecycleScope.launch {
                    delay(1500L)
                    if (ActiveCallStore.state.value.primary == null) {
                        finish()
                    } else {
                        endCloseScheduled = false
                    }
                }
            }
            return
        }
        endCloseScheduled = false

        // Call Waiting Card
        val waiting = storeState.waitingIncomingCall
        if (waiting != null) {
            cardCallWaiting.visibility = View.VISIBLE
            val wName = ContactHelper.getCachedContact(waiting.phoneNumber)?.name
                ?: waiting.phoneNumber
                ?: "Unknown"
            tvCallWaitingCaller.text = wName
            val canReply = canQuickReplyViaText(waiting.state, waiting.canRespondViaText, waiting.phoneNumber)
            btnWaitingMessage.visibility = if (canReply) View.VISIBLE else View.GONE
        } else {
            cardCallWaiting.visibility = View.GONE
        }

        // Secondary call / hold bar
        val secondary = storeState.secondary
        if (secondary != null) {
            bannerSecondaryCall.visibility = View.VISIBLE
            val secLabel = ContactHelper.getCachedContact(secondary.phoneNumber)?.name
                ?: secondary.phoneNumber
                ?: "Call"
            tvSecondaryCallInfo.text = "$secLabel • ${formatCallStateLabel(secondary.state)}"
        } else {
            bannerSecondaryCall.visibility = View.GONE
        }

        // Disconnect failure banner
        val failureMsg = primary.session.disconnectFailedMessage
        if (!failureMsg.isNullOrBlank()) {
            tvDisconnectFailure.text = failureMsg
            tvDisconnectFailure.visibility = View.VISIBLE
        } else {
            tvDisconnectFailure.visibility = View.GONE
        }

        // Caller info (fast cache read + async IO refresh)
        val phone = if (primary.isConference) "Conference call" else primary.phoneNumber ?: "Unknown"
        if (primary.isConference) {
            tvCallerName.text = "Conference (${primary.childCallCount})"
            tvCallerNumber.visibility = View.GONE
            ivBackgroundPhoto.visibility = View.GONE
            viewPhotoScrim.visibility = View.GONE
            resetAvatarToDefault()
        } else {
            applyContactDisplay(phone, ContactHelper.getCachedContact(phone))
            if (lastLookedUpNumber != phone) {
                lastLookedUpNumber = phone
                contactLookupJob?.cancel()
                contactLookupJob = lifecycleScope.launch {
                    val resolved = ContactHelper.getContactAsync(this@CallActivity, phone)
                    if (lastLookedUpNumber == phone) {
                        applyContactDisplay(phone, resolved)
                    }
                }
            }
        }

        val simPart = primary.simAccountLabel?.let { " • $it" }.orEmpty()
        tvDirection.text = "${CallStateNames.direction(primary.direction)} • Cellular$simPart"

        val ringing = primary.state == Call.STATE_RINGING && waiting == null
        if (ringing) {
            tvCallStatusChip.text = "INCOMING CALL"
            tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip)
            tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
            layoutIncomingActions.visibility = View.VISIBLE
            val canReply = canQuickReplyViaText(primary.state, primary.canRespondViaText, primary.phoneNumber)
            layoutIncomingReply.visibility = if (canReply) View.VISIBLE else View.GONE
            layoutOngoingActions.visibility = View.GONE
            layoutInCallDialpad.visibility = View.GONE
            cardPresenceAlert.visibility = View.GONE
            cardNextCheck.visibility = View.GONE
        } else {
            layoutIncomingActions.visibility = View.GONE
            layoutOngoingActions.visibility = View.VISIBLE

            // Hold button visual state
            val isHeld = primary.state == Call.STATE_HOLDING
            if (isHeld) {
                btnHold.setBackgroundResource(R.drawable.bg_in_call_action_active)
                btnHold.setColorFilter(ContextCompat.getColor(this, R.color.cg_on_primary))
                tvHoldLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
                tvHoldLabel.text = "Resume"
            } else {
                btnHold.setBackgroundResource(R.drawable.bg_in_call_action)
                btnHold.setColorFilter(ContextCompat.getColor(this, R.color.cg_text_secondary))
                tvHoldLabel.setTextColor(ContextCompat.getColor(this, R.color.cg_text_secondary))
                tvHoldLabel.text = "Hold"
            }
            btnHold.alpha = if (isHeld || primary.canHold) 1.0f else 0.45f

            // Add Call / Merge dynamic button
            val showMerge = primary.canMergeConference || primary.conferenceableCallIds.isNotEmpty()
            if (showMerge) {
                btnAddOrMerge.setImageResource(R.drawable.ic_merge)
                tvAddOrMergeLabel.text = "Merge"
                btnAddOrMerge.alpha = 1.0f
            } else {
                btnAddOrMerge.setImageResource(R.drawable.ic_add_call)
                tvAddOrMergeLabel.text = "Add call"
                val canAdd = canOfferAddCall(
                    telecomCanAddCall = POCInCallService.canAddAnotherCall(),
                    activeCallState = primary.state,
                    hasHoldCapability = primary.canHold,
                    totalCallCount = storeState.calls.size,
                    isEmergencyCall = primary.isEmergency,
                    hasPendingPlacement = addCallInFlight,
                )
                btnAddOrMerge.alpha = if (canAdd) 1.0f else 0.45f
            }

            val session = primary.session
            when {
                storeState.roleLost -> {
                    tvCallStatusChip.text = "PROTECTION INACTIVE"
                    tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip)
                    tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_missed_call))
                    cardPresenceAlert.visibility = View.GONE
                    cardNextCheck.visibility = View.GONE
                }
                primary.isConference -> {
                    tvCallStatusChip.text = "CONFERENCE • TIMER PAUSED"
                    tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip)
                    tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
                    cardPresenceAlert.visibility = View.GONE
                    cardNextCheck.visibility = View.GONE
                }
                primary.isEmergency -> {
                    tvCallStatusChip.text = "EMERGENCY CALL"
                    tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip_selected)
                    tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_on_primary))
                    cardPresenceAlert.visibility = View.GONE
                    cardNextCheck.visibility = if (primary.state == Call.STATE_ACTIVE) View.VISIBLE else View.GONE
                    btnToggleCallProtection.visibility = View.GONE
                }
                session.state == SessionState.WAITING_FOR_CONFIRMATION -> {
                    tvCallStatusChip.text = "CALL LIMIT REACHED"
                    tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip_selected)
                    tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_on_primary))
                    cardPresenceAlert.visibility = View.VISIBLE
                    cardNextCheck.visibility = View.GONE

                    val policy = CallPolicyRepository.getPolicy()
                    val snoozeText = formatSeconds(policy.snoozeDurationSeconds)
                    btnSnooze.text = "I'm Here (+$snoozeText)"
                    tvPresenceCountdown.text = if (session.alertSuppressedNoSurface) {
                        "Auto-disconnect paused (notifications blocked)"
                    } else {
                        "Auto-disconnect in ${session.confirmationRemainingSeconds}s"
                    }
                }
                session.state == SessionState.HOLDING -> {
                    tvCallStatusChip.text = "ON HOLD (TIMER PAUSED)"
                    tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip)
                    tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
                    cardPresenceAlert.visibility = View.GONE
                    cardNextCheck.visibility = View.GONE
                }
                session.state == SessionState.SNOOZED -> {
                    tvCallStatusChip.text = "SNOOZED (CHECK #${session.snoozeCount})"
                    tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip)
                    tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
                    cardPresenceAlert.visibility = View.GONE
                    cardNextCheck.visibility = View.VISIBLE
                    btnToggleCallProtection.visibility = View.VISIBLE
                }
                else -> {
                    tvCallStatusChip.text = formatCallStateLabel(primary.state, primary.session.terminationReason)
                    tvCallStatusChip.setBackgroundResource(R.drawable.bg_chip)
                    tvCallStatusChip.setTextColor(ContextCompat.getColor(this, R.color.cg_primary))
                    cardPresenceAlert.visibility = View.GONE
                    cardNextCheck.visibility = if (primary.state == Call.STATE_ACTIVE) View.VISIBLE else View.GONE
                    btnToggleCallProtection.visibility = View.VISIBLE
                }
            }

            btnToggleCallProtection.text = if (primary.perCallProtectionDisabled) {
                "Resume timer for this call"
            } else {
                "Pause timer for this call"
            }
        }

        renderPocResults(storeState)
    }

    private fun applyContactDisplay(phone: String, contact: ContactHelper.ContactDetails?) {
        if (contact != null) {
            tvCallerName.text = contact.name
            tvCallerNumber.text = phone
            tvCallerNumber.visibility = View.VISIBLE
            if (!contact.photoUri.isNullOrBlank()) {
                try {
                    val photoUri = Uri.parse(contact.photoUri)
                    ivBackgroundPhoto.setImageURI(photoUri)
                    ivBackgroundPhoto.visibility = View.VISIBLE
                    viewPhotoScrim.visibility = View.VISIBLE

                    ivAvatar.clearColorFilter()
                    ivAvatar.setImageURI(photoUri)
                    ivAvatar.clipToOutline = true
                    ivAvatar.scaleType = ImageView.ScaleType.CENTER_CROP
                    ivAvatar.setPadding(0, 0, 0, 0)
                } catch (_: Exception) {
                    ivBackgroundPhoto.visibility = View.GONE
                    viewPhotoScrim.visibility = View.GONE
                    resetAvatarToDefault()
                }
            } else {
                ivBackgroundPhoto.visibility = View.GONE
                viewPhotoScrim.visibility = View.GONE
                resetAvatarToDefault()
            }
        } else {
            tvCallerName.text = phone
            tvCallerNumber.visibility = View.GONE
            ivBackgroundPhoto.visibility = View.GONE
            viewPhotoScrim.visibility = View.GONE
            resetAvatarToDefault()
        }
    }

    private fun maybeShowSimPicker(storeState: StoreState) {
        val pendingCallId = storeState.pendingAccountCallId
        val accounts = storeState.availableAccounts
        if (pendingCallId == null || accounts.isEmpty()) {
            simDialog?.dismiss()
            simDialog = null
            simDialogCallId = null
            return
        }
        if (simDialog?.isShowing == true && simDialogCallId == pendingCallId) {
            return
        }
        simDialog?.dismiss()
        val labels = accounts.map { acc ->
            val suffix = if (acc.isAvailable) "" else " (Unavailable)"
            val sub = acc.subText?.let { " — $it" }.orEmpty()
            "${acc.label}$sub$suffix"
        }.toTypedArray()

        simDialogCallId = pendingCallId
        simDialog = AlertDialog.Builder(this)
            .setTitle("Choose SIM")
            .setItems(labels) { _, which ->
                val chosen = accounts.getOrNull(which) ?: return@setItems
                if (!chosen.isAvailable) {
                    Toast.makeText(this, "${chosen.label} is currently unavailable", Toast.LENGTH_SHORT).show()
                } else {
                    ActiveCallStore.selectPhoneAccount(pendingCallId, chosen.handle)
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                ActiveCallStore.cancelAccountSelection(pendingCallId)
            }
            .setCancelable(false)
            .show()
    }

    private fun renderTimers(storeState: StoreState) {
        val primary = storeState.primary ?: return
        val since = primary.activeSinceElapsedMs
        if (since != null) {
            val elapsedSec = ((SystemClock.elapsedRealtime() - since) / 1000L).coerceAtLeast(0)
            tvCallDuration.text = "%02d:%02d".format(elapsedSec / 60, elapsedSec % 60)
        } else {
            tvCallDuration.text = "00:00"
        }

        if (CallRecorder.isRecording.value) {
            val recSec = CallRecorder.getRecordingDurationSeconds()
            tvRecordingBadge.text = "REC %02d:%02d".format(recSec / 60, recSec % 60)
        }

        val session = primary.session
        val policy = CallPolicyRepository.getPolicy()
        when {
            primary.isConference -> {
                tvNextCheckPolicy.text = "Conference call"
                tvNextCheckCountdown.text = "Auto-disconnect paused"
            }
            primary.isEmergency -> {
                tvNextCheckPolicy.text = "Emergency call"
                tvNextCheckCountdown.text = "Protection disabled"
            }
            !session.protectionEnabled -> {
                tvNextCheckPolicy.text = "CallGuard protection paused"
                tvNextCheckCountdown.text = "No automatic disconnect"
            }
            else -> {
                val limitStr = formatSeconds(policy.maxDurationSeconds)
                val snoozeStr = formatSeconds(policy.snoozeDurationSeconds)
                tvNextCheckPolicy.text = "Limit: $limitStr | Snooze: $snoozeStr"
                val remainSec = session.secondsUntilNextCheck
                tvNextCheckCountdown.text = "Next presence check in: %02d:%02d".format(remainSec / 60, remainSec % 60)
            }
        }
    }

    private fun renderPocResults(storeState: StoreState) {
        val records = storeState.records
        if (records.isEmpty()) {
            tvPocResult.text = "No disconnect test run yet."
            btnPocRemoteYes.isEnabled = false
            btnPocRemoteNo.isEnabled = false
        } else {
            val last = records.last()
            val telecom = when (last.outcome) {
                DisconnectOutcome.PENDING -> "waiting..."
                DisconnectOutcome.TELECOM_CONFIRMED ->
                    "confirmed in ${(last.endedAtElapsedMs ?: last.requestedAtElapsedMs) - last.requestedAtElapsedMs} ms"
                DisconnectOutcome.NO_CONFIRMATION -> "NOT confirmed"
            }
            val remote = when (last.remoteConfirmed) {
                null -> "awaiting check"
                true -> "yes, ended"
                false -> "NO, still on"
            }
            tvPocResult.text = "Latest Test: Telecom $telecom | Remote: $remote => ${verdictOf(last)}"
            btnPocRemoteYes.isEnabled = true
            btnPocRemoteNo.isEnabled = true
        }
    }

    private fun formatSeconds(seconds: Long): String {
        return if (seconds >= 60) {
            if (seconds % 60 == 0L) "${seconds / 60}m" else "${seconds / 60}m ${seconds % 60}s"
        } else {
            "${seconds}s"
        }
    }

    private fun resetAvatarToDefault() {
        ivAvatar.setImageResource(R.drawable.ic_call)
        ivAvatar.setColorFilter(ContextCompat.getColor(this, R.color.cg_primary))
        ivAvatar.scaleType = ImageView.ScaleType.FIT_CENTER
        val pad = (20 * resources.displayMetrics.density).toInt()
        ivAvatar.setPadding(pad, pad, pad, pad)
    }
}
