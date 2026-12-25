package com.example.callguard

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Unified full-screen Caller & Contact Details screen.
 * Consolidates ContactDetailActivity + CallDetailsDialog into one screen.
 *
 * Accepts:
 * - EXTRA_CONTACT_LOOKUP_KEY (stable reference for saved contacts)
 * - EXTRA_CONTACT_ID (optional fallback)
 * - EXTRA_PHONE_NUMBER (for unsaved or specific-number entry)
 * - EXTRA_CALL_ID (optional: when present, displays Call Details card & Delete call record)
 *
 * Synchronizes the opt-in Automatic Call Ending toggle in real time with AutoEndContactRepository.
 */
class CallerDetailActivity : AppCompatActivity() {

    private lateinit var btnBack: ImageButton
    private lateinit var btnStar: ImageButton
    private lateinit var ivAvatar: ImageView
    private lateinit var tvInitials: TextView
    private lateinit var tvName: TextView
    private lateinit var tvNumber: TextView
    private lateinit var tvAccount: TextView

    private lateinit var actCall: LinearLayout
    private lateinit var actMessage: LinearLayout
    private lateinit var actHistory: LinearLayout
    private lateinit var actEditOrSave: LinearLayout
    private lateinit var tvActEditOrSave: TextView

    private lateinit var cardCallDetails: LinearLayout
    private lateinit var tvCallDetailsBody: TextView

    private lateinit var cardAutoEndToggle: LinearLayout
    private lateinit var rowSingleAutoEnd: LinearLayout
    private lateinit var tvAutoEndStatus: TextView
    private lateinit var swCallerAutoEnd: SwitchCompat

    private lateinit var cardCallerNumbers: LinearLayout
    private lateinit var layoutCallerNumbersList: LinearLayout

    private lateinit var cardPreferredSim: LinearLayout
    private lateinit var tvPreferredSimValue: TextView
    private lateinit var btnChangePreferredSim: Button

    private lateinit var btnCopy: Button
    private lateinit var btnShare: Button
    private lateinit var dividerDeleteRecord: View
    private lateinit var btnDeleteRecord: Button
    private lateinit var dividerDeleteContact: View
    private lateinit var btnDeleteContact: Button

    private var extraLookupKey: String? = null
    private var extraContactId: String? = null
    private var extraPhoneNumber: String? = null
    private var extraCallId: String? = null

    private var resolvedDetail: ContactHelper.FullContactDetail? = null
    private var resolvedCallRecord: CallRecord? = null
    private var pendingWriteAction: (() -> Unit)? = null
    private var suppressSwitchCallback = false

    private val dateTimeFormat = SimpleDateFormat("MMM dd, yyyy • hh:mm:ss a", Locale.getDefault())

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = pendingWriteAction
            pendingWriteAction = null
            if (granted) {
                action?.invoke()
            } else {
                openSystemEditFallback()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AutoEndContactRepository.init(this)
        CallHistoryRepository.init(this)
        SimPreferenceRepository.init(this)
        setContentView(R.layout.activity_caller_detail)

        extraLookupKey = intent.getStringExtra(EXTRA_CONTACT_LOOKUP_KEY)
        extraContactId = intent.getStringExtra(EXTRA_CONTACT_ID)
        extraPhoneNumber = intent.getStringExtra(EXTRA_PHONE_NUMBER)
        extraCallId = intent.getStringExtra(EXTRA_CALL_ID)

        bindViews()
        setupListeners()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AutoEndContactRepository.enabledNumbersFlow.collect {
                        refreshAutoEndUi()
                    }
                }
                launch {
                    CallPolicyRepository.policyFlow.collect {
                        refreshAutoEndUi()
                    }
                }
                launch {
                    CallHistoryRepository.historyFlow.collect { records ->
                        if (!extraCallId.isNullOrBlank()) {
                            resolvedCallRecord = records.firstOrNull { it.callId == extraCallId }
                            renderCallDetailsCard()
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadCallerData()
    }

    private fun bindViews() {
        btnBack = findViewById(R.id.btnCallerBack)
        btnStar = findViewById(R.id.btnCallerStar)
        ivAvatar = findViewById(R.id.ivCallerAvatar)
        tvInitials = findViewById(R.id.tvCallerInitials)
        tvName = findViewById(R.id.tvCallerDetailName)
        tvNumber = findViewById(R.id.tvCallerDetailNumber)
        tvAccount = findViewById(R.id.tvCallerDetailAccount)

        actCall = findViewById(R.id.actCall)
        actMessage = findViewById(R.id.actMessage)
        actHistory = findViewById(R.id.actHistory)
        actEditOrSave = findViewById(R.id.actEditOrSave)
        tvActEditOrSave = findViewById(R.id.tvActEditOrSave)

        cardCallDetails = findViewById(R.id.cardCallDetails)
        tvCallDetailsBody = findViewById(R.id.tvCallDetailsBody)

        cardAutoEndToggle = findViewById(R.id.cardAutoEndToggle)
        rowSingleAutoEnd = findViewById(R.id.rowSingleAutoEnd)
        tvAutoEndStatus = findViewById(R.id.tvAutoEndStatus)
        swCallerAutoEnd = findViewById(R.id.swCallerAutoEnd)

        cardCallerNumbers = findViewById(R.id.cardCallerNumbers)
        layoutCallerNumbersList = findViewById(R.id.layoutCallerNumbersList)

        cardPreferredSim = findViewById(R.id.cardPreferredSim)
        tvPreferredSimValue = findViewById(R.id.tvPreferredSimValue)
        btnChangePreferredSim = findViewById(R.id.btnChangePreferredSim)

        btnCopy = findViewById(R.id.btnCallerCopy)
        btnShare = findViewById(R.id.btnCallerShare)
        dividerDeleteRecord = findViewById(R.id.dividerDeleteRecord)
        btnDeleteRecord = findViewById(R.id.btnCallerDeleteRecord)
        dividerDeleteContact = findViewById(R.id.dividerDeleteContact)
        btnDeleteContact = findViewById(R.id.btnCallerDeleteContact)
    }

    private fun setupListeners() {
        btnBack.setOnClickListener { finish() }

        btnStar.setOnClickListener {
            val detail = resolvedDetail ?: return@setOnClickListener
            runWithWritePermission {
                val target = !detail.isStarred
                if (ContactHelper.setStarred(this, detail.id, target)) {
                    Toast.makeText(
                        this,
                        if (target) "Added to favourites" else "Removed from favourites",
                        Toast.LENGTH_SHORT,
                    ).show()
                    loadCallerData()
                }
            }
        }

        actCall.setOnClickListener {
            val detail = resolvedDetail
            val primary = primaryNumber()
            if (detail != null && detail.numbers.size > 1) {
                QuickCallSheet.showMulti(
                    context = this,
                    numbers = detail.numbers.map { QuickCallSheet.NumberOption(it.number, it.typeLabel()) },
                    displayName = detail.name,
                    photoUri = detail.photoUri,
                )
            } else if (!primary.isNullOrBlank()) {
                QuickCallSheet.show(
                    context = this,
                    phoneNumber = primary,
                    displayName = detail?.name,
                    photoUri = detail?.photoUri,
                )
            }
        }

        actMessage.setOnClickListener {
            primaryNumber()?.let { CallActionHelpers.openSms(this, it) }
        }

        actHistory.setOnClickListener {
            val detail = resolvedDetail
            val intent = Intent(this, CallerHistoryActivity::class.java).apply {
                if (detail != null && detail.numbers.size > 1) {
                    putStringArrayListExtra(
                        CallerHistoryActivity.EXTRA_PHONE_NUMBERS,
                        ArrayList(detail.numbers.map { it.number }),
                    )
                    putExtra(CallerHistoryActivity.EXTRA_CONTACT_LOOKUP_KEY, detail.lookupKey)
                    putExtra(CallerHistoryActivity.EXTRA_DISPLAY_NAME, detail.name)
                } else {
                    primaryNumber()?.let { putExtra(CallerHistoryActivity.EXTRA_PHONE_NUMBER, it) }
                    detail?.lookupKey?.let { putExtra(CallerHistoryActivity.EXTRA_CONTACT_LOOKUP_KEY, it) }
                    detail?.name?.let { putExtra(CallerHistoryActivity.EXTRA_DISPLAY_NAME, it) }
                }
            }
            startActivity(intent)
        }

        actEditOrSave.setOnClickListener {
            val detail = resolvedDetail
            if (detail != null) {
                startActivity(
                    Intent(this, ContactEditorActivity::class.java).apply {
                        putExtra(ContactEditorActivity.EXTRA_CONTACT_ID, detail.id)
                    },
                )
            } else {
                val num = primaryNumber().orEmpty()
                startActivity(
                    Intent(this, ContactEditorActivity::class.java).apply {
                        putExtra(ContactEditorActivity.EXTRA_PREFILL_NUMBER, num)
                    },
                )
            }
        }

        swCallerAutoEnd.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchCallback) return@setOnCheckedChangeListener
            val num = primaryNumber() ?: return@setOnCheckedChangeListener
            AutoEndContactRepository.setNumberEnabled(num, isChecked, resolvedDetail?.lookupKey)
            refreshAutoEndUi()
        }

        btnChangePreferredSim.setOnClickListener {
            primaryNumber()?.let { showPreferredSimPicker(it) }
        }

        btnCopy.setOnClickListener {
            primaryNumber()?.let { CallActionHelpers.copyNumber(this, it) }
        }
        btnShare.setOnClickListener {
            primaryNumber()?.let { CallActionHelpers.shareNumber(this, it) }
        }

        btnDeleteRecord.setOnClickListener {
            val rec = resolvedCallRecord ?: return@setOnClickListener
            CallActionHelpers.confirmDeleteLocalRecord(this, rec) {
                extraCallId = null
                resolvedCallRecord = null
                renderCallDetailsCard()
                Toast.makeText(this, "Record deleted from CallGuard", Toast.LENGTH_SHORT).show()
            }
        }

        btnDeleteContact.setOnClickListener {
            val detail = resolvedDetail ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("Delete ${detail.name}?")
                .setMessage("This will delete the contact from your device.")
                .setPositiveButton("Delete") { _, _ ->
                    runWithWritePermission {
                        if (ContactHelper.deleteContact(this, detail.id)) {
                            Toast.makeText(this, "Contact deleted", Toast.LENGTH_SHORT).show()
                            finish()
                        } else {
                            Toast.makeText(this, "Could not delete contact", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun primaryNumber(): String? =
        extraPhoneNumber?.takeIf { it.isNotBlank() }
            ?: resolvedDetail?.numbers?.firstOrNull()?.number

    private fun loadCallerData() {
        lifecycleScope.launch {
            val detail = ContactHelper.resolveContactDetailAsync(
                this@CallerDetailActivity,
                lookupKey = extraLookupKey,
                contactId = extraContactId,
                phoneNumber = extraPhoneNumber,
            )
            resolvedDetail = detail
            if (!extraCallId.isNullOrBlank()) {
                resolvedCallRecord = CallHistoryRepository.historyFlow.value.firstOrNull { it.callId == extraCallId }
            }
            renderAll()
        }
    }

    private fun renderAll() {
        val detail = resolvedDetail
        val num = primaryNumber().orEmpty()
        val isPrivate = PhoneNumberNormalizer.isPrivateOrUnavailable(num)

        if (detail != null) {
            tvName.text = detail.name
            tvNumber.text = num
            tvNumber.visibility = if (num.isNotBlank()) View.VISIBLE else View.GONE
            if (!detail.accountName.isNullOrBlank()) {
                tvAccount.text = detail.accountName
                tvAccount.visibility = View.VISIBLE
            } else {
                tvAccount.visibility = View.GONE
            }
            btnStar.visibility = View.VISIBLE
            btnStar.setColorFilter(
                ContextCompat.getColor(
                    this,
                    if (detail.isStarred) R.color.cg_primary else R.color.cg_text_secondary,
                ),
            )
            tvActEditOrSave.text = "Edit"
            dividerDeleteContact.visibility = View.VISIBLE
            btnDeleteContact.visibility = View.VISIBLE
            if (!detail.photoUri.isNullOrBlank()) {
                try {
                    ivAvatar.setImageURI(Uri.parse(detail.photoUri))
                    ivAvatar.visibility = View.VISIBLE
                    tvInitials.visibility = View.GONE
                } catch (_: Exception) {
                    showInitials(detail.name)
                }
            } else {
                showInitials(detail.name)
            }
        } else {
            tvName.text = if (isPrivate) (num.ifBlank { "Private number" }) else "Unsaved number"
            tvNumber.text = if (isPrivate) "Caller ID unavailable" else num
            tvNumber.visibility = View.VISIBLE
            tvAccount.visibility = View.GONE
            btnStar.visibility = View.GONE
            tvActEditOrSave.text = "Save"
            dividerDeleteContact.visibility = View.GONE
            btnDeleteContact.visibility = View.GONE
            showInitials(if (isPrivate) "?" else "#")
        }

        val dialableVisibility = if (isPrivate) View.GONE else View.VISIBLE
        actCall.visibility = dialableVisibility
        actMessage.visibility = dialableVisibility
        actEditOrSave.visibility = dialableVisibility
        btnCopy.visibility = dialableVisibility
        btnShare.visibility = dialableVisibility
        cardAutoEndToggle.visibility = dialableVisibility

        renderCallDetailsCard()
        renderMultiNumbersCard()
        refreshAutoEndUi()
        refreshPreferredSimCard()
    }

    private fun renderCallDetailsCard() {
        val rec = resolvedCallRecord
        if (rec == null) {
            cardCallDetails.visibility = View.GONE
            dividerDeleteRecord.visibility = View.GONE
            btnDeleteRecord.visibility = View.GONE
            return
        }
        cardCallDetails.visibility = View.VISIBLE
        dividerDeleteRecord.visibility = View.VISIBLE
        btnDeleteRecord.visibility = View.VISIBLE

        val dur = "%02d:%02d".format(rec.durationSeconds / 60, rec.durationSeconds % 60)
        tvCallDetailsBody.text = buildString {
            appendLine("Call type: ${rec.callType.name.lowercase().replaceFirstChar { it.uppercase() }}")
            appendLine("Started: ${dateTimeFormat.format(Date(rec.startTimestamp))}")
            rec.connectedTimestamp?.let { appendLine("Connected: ${dateTimeFormat.format(Date(it))}") }
            appendLine("Ended: ${dateTimeFormat.format(Date(rec.endTimestamp))}")
            appendLine("Duration: $dur")
            appendLine("Ended by: ${CallActionHelpers.formatTerminationReason(rec.terminationReason)}")
            rec.simAccount?.let { appendLine("SIM: $it") }
            appendLine("Snoozes: ${rec.snoozeCount}")
            append("Protection active: ${if (rec.protectionEnabled) "Yes" else "No"}")
        }
    }

    private fun renderMultiNumbersCard() {
        val detail = resolvedDetail
        if (detail == null || detail.numbers.size <= 1) {
            cardCallerNumbers.visibility = View.GONE
            return
        }
        cardCallerNumbers.visibility = View.VISIBLE
        layoutCallerNumbersList.removeAllViews()
        val padV = (8 * resources.displayMetrics.density).toInt()

        for (item in detail.numbers) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, padV, 0, padV)
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    QuickCallSheet.show(this@CallerDetailActivity, item.number, detail.name, detail.photoUri)
                }
            }
            val numTv = TextView(this).apply {
                text = item.number
                setTextColor(ContextCompat.getColor(this@CallerDetailActivity, R.color.cg_text_primary))
                textSize = 14f
            }
            val typeTv = TextView(this).apply {
                text = item.typeLabel()
                setTextColor(ContextCompat.getColor(this@CallerDetailActivity, R.color.cg_text_secondary))
                textSize = 12f
            }
            textCol.addView(numTv)
            textCol.addView(typeTv)

            val histBtn = Button(this).apply {
                text = "History"
                isAllCaps = false
                textSize = 12f
                stateListAnimator = null
                background = null
                setTextColor(ContextCompat.getColor(this@CallerDetailActivity, R.color.cg_primary))
                minHeight = (48 * resources.displayMetrics.density).toInt()
                setOnClickListener {
                    startActivity(
                        Intent(this@CallerDetailActivity, CallerHistoryActivity::class.java).apply {
                            putExtra(CallerHistoryActivity.EXTRA_PHONE_NUMBER, item.number)
                            putExtra(CallerHistoryActivity.EXTRA_DISPLAY_NAME, detail.name)
                            detail.lookupKey?.let { putExtra(CallerHistoryActivity.EXTRA_CONTACT_LOOKUP_KEY, it) }
                        },
                    )
                }
            }

            // Per-number Automatic Call Ending switch (independent per phone number!)
            val sw = SwitchCompat(this).apply {
                isChecked = AutoEndContactRepository.isNumberEnabled(item.number)
                minHeight = (48 * resources.displayMetrics.density).toInt()
                setOnCheckedChangeListener { _, checked ->
                    AutoEndContactRepository.setNumberEnabled(item.number, checked, detail.lookupKey)
                    refreshAutoEndUi()
                }
            }
            row.addView(textCol)
            row.addView(histBtn)
            row.addView(sw)
            layoutCallerNumbersList.addView(row)
        }
    }

    private fun refreshAutoEndUi() {
        val num = primaryNumber() ?: return
        val enabled = AutoEndContactRepository.isNumberEnabled(num)
        val policy = CallPolicyRepository.getPolicy()
        suppressSwitchCallback = true
        swCallerAutoEnd.isChecked = enabled
        suppressSwitchCallback = false

        tvAutoEndStatus.text = when {
            enabled && !policy.protectionEnabled ->
                "Enabled, but master Automatic Call Ending is currently OFF."
            enabled -> {
                val lim = formatDuration(policy.maxDurationSeconds)
                val snz = formatDuration(policy.snoozeDurationSeconds)
                "Monitored: $lim limit • $snz snooze."
            }
            else -> "Presence checks are disabled for this number."
        }
    }

    private fun refreshPreferredSimCard() {
        val num = primaryNumber()
        val accounts = CallPlacementController.getAvailableAccounts(this)
        if (num.isNullOrBlank() || PhoneNumberNormalizer.isPrivateOrUnavailable(num) || accounts.size < 2) {
            cardPreferredSim.visibility = View.GONE
            return
        }
        cardPreferredSim.visibility = View.VISIBLE
        val remembered = SimPreferenceRepository.getRememberedIdentity(num)
        val matched = remembered?.let { id ->
            accounts.firstOrNull { AccountIdentity.fromHandle(it.handle) == id }
        }
        tvPreferredSimValue.text = when {
            matched != null -> matched.label
            remembered != null -> "Saved SIM (unavailable)"
            else -> "Always ask"
        }
    }

    private fun showPreferredSimPicker(number: String) {
        val accounts = CallPlacementController.getAvailableAccounts(this)
        val labels = (listOf("Always ask") + accounts.map { acc ->
            if (acc.isAvailable) acc.label else "${acc.label} (Unavailable)"
        }).toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Preferred SIM")
            .setItems(labels) { _, which ->
                if (which == 0) {
                    SimPreferenceRepository.clearRememberedSim(number)
                } else {
                    val chosen = accounts.getOrNull(which - 1) ?: return@setItems
                    if (!chosen.isAvailable) {
                        Toast.makeText(this, "${chosen.label} is unavailable", Toast.LENGTH_SHORT).show()
                        return@setItems
                    }
                    SimPreferenceRepository.rememberSimForContact(number, chosen.handle)
                }
                refreshPreferredSimCard()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runWithWritePermission(action: () -> Unit) {
        if (ContactHelper.hasWritePermission(this)) {
            action()
        } else {
            pendingWriteAction = action
            writePermissionLauncher.launch(Manifest.permission.WRITE_CONTACTS)
        }
    }

    private fun openSystemEditFallback() {
        val detail = resolvedDetail ?: return
        try {
            val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, detail.id)
            startActivity(Intent(Intent.ACTION_EDIT, uri))
        } catch (_: Exception) {}
    }

    private fun showInitials(label: String) {
        ivAvatar.visibility = View.GONE
        tvInitials.visibility = View.VISIBLE
        tvInitials.text = label.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    }

    private fun formatDuration(seconds: Long): String = when {
        seconds % 3600L == 0L -> "${seconds / 3600L}h"
        seconds % 60L == 0L -> "${seconds / 60L}m"
        else -> "${seconds}s"
    }

    companion object {
        const val EXTRA_CONTACT_LOOKUP_KEY = "extra_contact_lookup_key"
        const val EXTRA_CONTACT_ID = "extra_contact_id"
        const val EXTRA_PHONE_NUMBER = "extra_phone_number"
        const val EXTRA_CALL_ID = "extra_call_id"
    }
}
