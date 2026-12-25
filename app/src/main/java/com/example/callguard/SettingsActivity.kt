package com.example.callguard

import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat

/**
 * Settings screen (Phase 2E):
 * - CallGuard protection toggle, limit/snooze/window, vibration, excluded numbers.
 * - Theme (Light / Dark / System), Default Launch Screen (Home / Keypad / Contacts).
 * - SIM preference mode, Default Phone status, Permissions Manager, Privacy actions, About.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var btnBack: ImageButton
    private lateinit var swProtectionEnabled: SwitchCompat
    private lateinit var tvProtectionSubtitle: TextView
    private lateinit var btnFullScreenPermission: Button

    private lateinit var etLimitValue: EditText
    private lateinit var spnLimitUnit: Spinner
    private lateinit var tvLimitError: TextView

    private lateinit var etSnoozeValue: EditText
    private lateinit var spnSnoozeUnit: Spinner
    private lateinit var tvSnoozeError: TextView

    private lateinit var tvWaitWindowLabel: TextView
    private lateinit var btnWindow15s: Button
    private lateinit var btnWindow30s: Button
    private lateinit var btnWindow45s: Button
    private lateinit var btnWindow60s: Button

    private lateinit var swVibration: SwitchCompat

    private lateinit var etExcludeNumber: EditText
    private lateinit var btnAddExcluded: Button
    private lateinit var layoutExcludedList: LinearLayout
    private lateinit var tvNoExcluded: TextView

    private lateinit var btnSave: Button

    // Quick presets
    private lateinit var btnPresetLimit30s: Button
    private lateinit var btnPresetLimit1m: Button
    private lateinit var btnPresetLimit5m: Button
    private lateinit var btnPresetLimit15m: Button
    private lateinit var btnPresetLimit30m: Button
    private lateinit var btnPresetLimit1h: Button
    private lateinit var btnPresetLimit3h: Button

    private lateinit var btnPresetSnooze30s: Button
    private lateinit var btnPresetSnooze1m: Button
    private lateinit var btnPresetSnooze2m: Button
    private lateinit var btnPresetSnooze5m: Button
    private lateinit var btnPresetSnooze10m: Button

    // General / Privacy / About
    private lateinit var btnThemeLight: Button
    private lateinit var btnThemeDark: Button
    private lateinit var btnThemeSystem: Button
    private lateinit var btnLaunchHome: Button
    private lateinit var btnLaunchKeypad: Button
    private lateinit var btnLaunchContacts: Button
    private lateinit var btnSimAsk: Button
    private lateinit var btnSimDeviceDefault: Button
    private lateinit var btnClearContactSims: Button
    private lateinit var tvDefaultPhoneStatus: TextView
    private lateinit var btnManageDefaultApp: Button
    private lateinit var btnManagePermissions: Button
    private lateinit var btnPrivacyClearLogs: Button
    private lateinit var btnPrivacyClearCache: Button
    private lateinit var btnPrivacyClearHistory: Button
    private lateinit var tvAboutVersion: TextView

    private var selectedWindowSeconds = 30L
    private val limitUnits = arrayOf(DurationUnit.MINUTES, DurationUnit.HOURS, DurationUnit.SECONDS)
    private val snoozeUnits = arrayOf(DurationUnit.MINUTES, DurationUnit.SECONDS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppPreferences.init(this)
        CallPolicyRepository.init(this)
        SimPreferenceRepository.init(this)
        setContentView(R.layout.activity_settings)

        bindViews()
        setupSpinners()
        populateCurrentValues()
        setupListeners()
        validateAll()
    }

    override fun onResume() {
        super.onResume()
        refreshFullScreenButton()
        refreshDefaultPhoneStatus()
    }

    private fun bindViews() {
        btnBack = findViewById(R.id.btnBack)
        swProtectionEnabled = findViewById(R.id.swProtectionEnabled)
        tvProtectionSubtitle = findViewById(R.id.tvProtectionSubtitle)
        btnFullScreenPermission = findViewById(R.id.btnFullScreenPermission)

        etLimitValue = findViewById(R.id.etLimitValue)
        spnLimitUnit = findViewById(R.id.spnLimitUnit)
        tvLimitError = findViewById(R.id.tvLimitError)

        etSnoozeValue = findViewById(R.id.etSnoozeValue)
        spnSnoozeUnit = findViewById(R.id.spnSnoozeUnit)
        tvSnoozeError = findViewById(R.id.tvSnoozeError)

        tvWaitWindowLabel = findViewById(R.id.tvWaitWindowLabel)
        btnWindow15s = findViewById(R.id.btnWindow15s)
        btnWindow30s = findViewById(R.id.btnWindow30s)
        btnWindow45s = findViewById(R.id.btnWindow45s)
        btnWindow60s = findViewById(R.id.btnWindow60s)

        swVibration = findViewById(R.id.swVibration)

        etExcludeNumber = findViewById(R.id.etExcludeNumber)
        btnAddExcluded = findViewById(R.id.btnAddExcluded)
        layoutExcludedList = findViewById(R.id.layoutExcludedList)
        tvNoExcluded = findViewById(R.id.tvNoExcluded)

        btnSave = findViewById(R.id.btnSave)

        btnPresetLimit30s = findViewById(R.id.btnPresetLimit30s)
        btnPresetLimit1m = findViewById(R.id.btnPresetLimit1m)
        btnPresetLimit5m = findViewById(R.id.btnPresetLimit5m)
        btnPresetLimit15m = findViewById(R.id.btnPresetLimit15m)
        btnPresetLimit30m = findViewById(R.id.btnPresetLimit30m)
        btnPresetLimit1h = findViewById(R.id.btnPresetLimit1h)
        btnPresetLimit3h = findViewById(R.id.btnPresetLimit3h)

        btnPresetSnooze30s = findViewById(R.id.btnPresetSnooze30s)
        btnPresetSnooze1m = findViewById(R.id.btnPresetSnooze1m)
        btnPresetSnooze2m = findViewById(R.id.btnPresetSnooze2m)
        btnPresetSnooze5m = findViewById(R.id.btnPresetSnooze5m)
        btnPresetSnooze10m = findViewById(R.id.btnPresetSnooze10m)

        btnThemeLight = findViewById(R.id.btnThemeLight)
        btnThemeDark = findViewById(R.id.btnThemeDark)
        btnThemeSystem = findViewById(R.id.btnThemeSystem)
        btnLaunchHome = findViewById(R.id.btnLaunchHome)
        btnLaunchKeypad = findViewById(R.id.btnLaunchKeypad)
        btnLaunchContacts = findViewById(R.id.btnLaunchContacts)
        btnSimAsk = findViewById(R.id.btnSimAsk)
        btnSimDeviceDefault = findViewById(R.id.btnSimDeviceDefault)
        btnClearContactSims = findViewById(R.id.btnClearContactSims)
        tvDefaultPhoneStatus = findViewById(R.id.tvDefaultPhoneStatus)
        btnManageDefaultApp = findViewById(R.id.btnManageDefaultApp)
        btnManagePermissions = findViewById(R.id.btnManagePermissions)
        btnPrivacyClearLogs = findViewById(R.id.btnPrivacyClearLogs)
        btnPrivacyClearCache = findViewById(R.id.btnPrivacyClearCache)
        btnPrivacyClearHistory = findViewById(R.id.btnPrivacyClearHistory)
        tvAboutVersion = findViewById(R.id.tvAboutVersion)
    }

    private fun setupSpinners() {
        spnLimitUnit.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            limitUnits.map { it.label },
        )
        spnSnoozeUnit.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            snoozeUnits.map { it.label },
        )
    }

    private fun populateCurrentValues() {
        val policy = CallPolicyRepository.getPolicy()
        swProtectionEnabled.isChecked = policy.protectionEnabled
        updateProtectionSubtitle(policy.protectionEnabled)

        val limitSec = policy.maxDurationSeconds
        if (limitSec % 3600L == 0L && limitSec > 0) {
            etLimitValue.setText((limitSec / 3600L).toString())
            spnLimitUnit.setSelection(1)
        } else if (limitSec % 60L == 0L) {
            etLimitValue.setText((limitSec / 60L).toString())
            spnLimitUnit.setSelection(0)
        } else {
            etLimitValue.setText(limitSec.toString())
            spnLimitUnit.setSelection(2)
        }

        val snoozeSec = policy.snoozeDurationSeconds
        if (snoozeSec % 60L == 0L) {
            etSnoozeValue.setText((snoozeSec / 60L).toString())
            spnSnoozeUnit.setSelection(0)
        } else {
            etSnoozeValue.setText(snoozeSec.toString())
            spnSnoozeUnit.setSelection(1)
        }

        selectedWindowSeconds = policy.confirmationWindowSeconds
        updateWindowButtons(selectedWindowSeconds)
        swVibration.isChecked = policy.vibrationEnabled
        renderExcludedNumbers(policy.excludedNumbers)
        refreshFullScreenButton()
        refreshThemeButtons()
        refreshLaunchScreenButtons()
        refreshSimModeButtons()
        refreshDefaultPhoneStatus()
        tvAboutVersion.text = "CallGuard v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    }

    private fun refreshThemeButtons() {
        val mode = AppPreferences.getThemeMode()
        updateHighlight(btnThemeLight, mode == ThemeMode.LIGHT)
        updateHighlight(btnThemeDark, mode == ThemeMode.DARK)
        updateHighlight(btnThemeSystem, mode == ThemeMode.SYSTEM)
    }

    private fun refreshLaunchScreenButtons() {
        val screen = AppPreferences.getLaunchScreen()
        updateHighlight(btnLaunchHome, screen == LaunchScreen.HOME)
        updateHighlight(btnLaunchKeypad, screen == LaunchScreen.KEYPAD)
        updateHighlight(btnLaunchContacts, screen == LaunchScreen.CONTACTS)
    }

    private fun refreshSimModeButtons() {
        val mode = SimPreferenceRepository.getDefaultMode()
        updateHighlight(btnSimAsk, mode == SimSelectionMode.ALWAYS_ASK)
        updateHighlight(btnSimDeviceDefault, mode == SimSelectionMode.DEVICE_DEFAULT)
    }

    private fun refreshDefaultPhoneStatus() {
        val held = DialerRoleManager(this).isDialerRoleHeld()
        tvDefaultPhoneStatus.text = if (held) {
            "Default phone app: Active"
        } else {
            "Default phone app: Not set"
        }
        tvDefaultPhoneStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (held) R.color.cg_incoming_call else R.color.cg_missed_call,
            ),
        )
    }

    private fun refreshFullScreenButton() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = getSystemService(NotificationManager::class.java)
            val granted = nm?.canUseFullScreenIntent() == true
            btnFullScreenPermission.visibility = if (granted) View.GONE else View.VISIBLE
        } else {
            btnFullScreenPermission.visibility = View.GONE
        }
    }

    private fun updateProtectionSubtitle(enabled: Boolean) {
        tvProtectionSubtitle.text = if (enabled) {
            "Automatic call duration checks and auto-disconnect are ON"
        } else {
            "Protection is OFF — no calls will be monitored or auto-disconnected"
        }
    }

    private fun setupListeners() {
        btnBack.setOnClickListener { finish() }

        swProtectionEnabled.setOnCheckedChangeListener { _, isChecked ->
            updateProtectionSubtitle(isChecked)
        }

        btnFullScreenPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                            Uri.parse("package:$packageName"),
                        ),
                    )
                } catch (_: Exception) {
                    Toast.makeText(this, "Open app notification settings to allow full-screen alerts", Toast.LENGTH_LONG).show()
                }
            }
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                validateAll()
            }
            override fun afterTextChanged(s: Editable?) {}
        }
        etLimitValue.addTextChangedListener(watcher)
        etSnoozeValue.addTextChangedListener(watcher)

        val spinnerListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                validateAll()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        spnLimitUnit.onItemSelectedListener = spinnerListener
        spnSnoozeUnit.onItemSelectedListener = spinnerListener

        btnPresetLimit30s.setOnClickListener { setLimit(30, 2) }
        btnPresetLimit1m.setOnClickListener { setLimit(1, 0) }
        btnPresetLimit5m.setOnClickListener { setLimit(5, 0) }
        btnPresetLimit15m.setOnClickListener { setLimit(15, 0) }
        btnPresetLimit30m.setOnClickListener { setLimit(30, 0) }
        btnPresetLimit1h.setOnClickListener { setLimit(1, 1) }
        btnPresetLimit3h.setOnClickListener { setLimit(3, 1) }

        btnPresetSnooze30s.setOnClickListener { setSnooze(30, 1) }
        btnPresetSnooze1m.setOnClickListener { setSnooze(1, 0) }
        btnPresetSnooze2m.setOnClickListener { setSnooze(2, 0) }
        btnPresetSnooze5m.setOnClickListener { setSnooze(5, 0) }
        btnPresetSnooze10m.setOnClickListener { setSnooze(10, 0) }

        btnWindow15s.setOnClickListener { updateWindowButtons(15L) }
        btnWindow30s.setOnClickListener { updateWindowButtons(30L) }
        btnWindow45s.setOnClickListener { updateWindowButtons(45L) }
        btnWindow60s.setOnClickListener { updateWindowButtons(60L) }

        btnAddExcluded.setOnClickListener {
            val raw = etExcludeNumber.text.toString().trim()
            if (CallPolicyRepository.addExcludedNumber(raw)) {
                etExcludeNumber.setText("")
                renderExcludedNumbers(CallPolicyRepository.getPolicy().excludedNumbers)
                Toast.makeText(this, "Number added to exclusions", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Enter a valid phone number", Toast.LENGTH_SHORT).show()
            }
        }

        btnSave.setOnClickListener { saveSettings() }

        // Theme buttons
        btnThemeLight.setOnClickListener {
            AppPreferences.setThemeMode(ThemeMode.LIGHT)
            refreshThemeButtons()
        }
        btnThemeDark.setOnClickListener {
            AppPreferences.setThemeMode(ThemeMode.DARK)
            refreshThemeButtons()
        }
        btnThemeSystem.setOnClickListener {
            AppPreferences.setThemeMode(ThemeMode.SYSTEM)
            refreshThemeButtons()
        }

        // Launch screen buttons
        btnLaunchHome.setOnClickListener {
            AppPreferences.setLaunchScreen(LaunchScreen.HOME)
            refreshLaunchScreenButtons()
        }
        btnLaunchKeypad.setOnClickListener {
            AppPreferences.setLaunchScreen(LaunchScreen.KEYPAD)
            refreshLaunchScreenButtons()
        }
        btnLaunchContacts.setOnClickListener {
            AppPreferences.setLaunchScreen(LaunchScreen.CONTACTS)
            refreshLaunchScreenButtons()
        }

        // SIM preferences
        btnSimAsk.setOnClickListener {
            SimPreferenceRepository.setDefaultPreference(SimSelectionMode.ALWAYS_ASK)
            refreshSimModeButtons()
        }
        btnSimDeviceDefault.setOnClickListener {
            SimPreferenceRepository.setDefaultPreference(SimSelectionMode.DEVICE_DEFAULT)
            refreshSimModeButtons()
        }
        btnClearContactSims.setOnClickListener {
            SimPreferenceRepository.clearAllContactSims()
            Toast.makeText(this, "Cleared remembered contact SIMs", Toast.LENGTH_SHORT).show()
        }

        btnManageDefaultApp.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Unable to open default app settings", Toast.LENGTH_SHORT).show()
            }
        }

        btnManagePermissions.setOnClickListener {
            startActivity(Intent(this, PermissionsActivity::class.java))
        }

        // Privacy actions
        btnPrivacyClearLogs.setOnClickListener {
            CallStateLogger.clear()
            Toast.makeText(this, "Diagnostic logs cleared", Toast.LENGTH_SHORT).show()
        }
        btnPrivacyClearCache.setOnClickListener {
            ContactHelper.clearCache()
            Toast.makeText(this, "Contact cache cleared", Toast.LENGTH_SHORT).show()
        }
        btnPrivacyClearHistory.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear local call history?")
                .setMessage("Removes all call records from CallGuard only. Android's system call log is not changed.")
                .setPositiveButton("Clear") { _, _ ->
                    CallHistoryRepository.clear()
                    Toast.makeText(this, "Local call history cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun renderExcludedNumbers(numbers: Set<String>) {
        layoutExcludedList.removeAllViews()
        if (numbers.isEmpty()) {
            tvNoExcluded.visibility = View.VISIBLE
            return
        }
        tvNoExcluded.visibility = View.GONE
        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (8 * resources.displayMetrics.density).toInt()
        val marginB = (6 * resources.displayMetrics.density).toInt()

        for (num in numbers.sorted()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_input_field)
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = marginB }
            }
            val tv = TextView(this).apply {
                text = PiiMasker.maskPhoneNumber(num)
                setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.cg_text_primary))
                textSize = 14f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val removeBtn = TextView(this).apply {
                text = "Remove"
                setTextColor(ContextCompat.getColor(this@SettingsActivity, R.color.cg_missed_call))
                textSize = 13f
                setPadding(padH, 0, 0, 0)
                setOnClickListener {
                    CallPolicyRepository.removeExcludedNumber(num)
                    renderExcludedNumbers(CallPolicyRepository.getPolicy().excludedNumbers)
                }
            }
            row.addView(tv)
            row.addView(removeBtn)
            layoutExcludedList.addView(row)
        }
    }

    private fun setLimit(value: Long, unitIndex: Int) {
        etLimitValue.setText(value.toString())
        spnLimitUnit.setSelection(unitIndex)
        validateAll()
    }

    private fun setSnooze(value: Long, unitIndex: Int) {
        etSnoozeValue.setText(value.toString())
        spnSnoozeUnit.setSelection(unitIndex)
        validateAll()
    }

    private fun validateAll(): Boolean {
        val limitUnit = limitUnits.getOrNull(spnLimitUnit.selectedItemPosition)
        val limitRes = CallPolicyRepository.validateLimitInput(etLimitValue.text.toString(), limitUnit)
        val limitValid = when (limitRes) {
            is ValidationResult.Valid -> {
                tvLimitError.visibility = View.GONE
                true
            }
            is ValidationResult.Invalid -> {
                tvLimitError.text = limitRes.message
                tvLimitError.visibility = View.VISIBLE
                false
            }
        }

        val snoozeUnit = snoozeUnits.getOrNull(spnSnoozeUnit.selectedItemPosition)
        val snoozeRes = CallPolicyRepository.validateSnoozeInput(etSnoozeValue.text.toString(), snoozeUnit)
        val snoozeValid = when (snoozeRes) {
            is ValidationResult.Valid -> {
                tvSnoozeError.visibility = View.GONE
                true
            }
            is ValidationResult.Invalid -> {
                tvSnoozeError.text = snoozeRes.message
                tvSnoozeError.visibility = View.VISIBLE
                false
            }
        }

        val windowValid = CallPolicyRepository.validateWindowSeconds(selectedWindowSeconds) is ValidationResult.Valid
        val allValid = limitValid && snoozeValid && windowValid
        btnSave.isEnabled = allValid
        btnSave.alpha = if (allValid) 1.0f else 0.5f

        val activeLimit = (limitRes as? ValidationResult.Valid)?.seconds
        updateHighlight(btnPresetLimit30s, activeLimit == 30L)
        updateHighlight(btnPresetLimit1m, activeLimit == 60L)
        updateHighlight(btnPresetLimit5m, activeLimit == 300L)
        updateHighlight(btnPresetLimit15m, activeLimit == 900L)
        updateHighlight(btnPresetLimit30m, activeLimit == 1800L)
        updateHighlight(btnPresetLimit1h, activeLimit == 3600L)
        updateHighlight(btnPresetLimit3h, activeLimit == 10800L)

        val activeSnooze = (snoozeRes as? ValidationResult.Valid)?.seconds
        updateHighlight(btnPresetSnooze30s, activeSnooze == 30L)
        updateHighlight(btnPresetSnooze1m, activeSnooze == 60L)
        updateHighlight(btnPresetSnooze2m, activeSnooze == 120L)
        updateHighlight(btnPresetSnooze5m, activeSnooze == 300L)
        updateHighlight(btnPresetSnooze10m, activeSnooze == 600L)

        return allValid
    }

    private fun updateWindowButtons(seconds: Long) {
        selectedWindowSeconds = seconds
        tvWaitWindowLabel.text = "Wait window before auto-disconnect: ${seconds}s"
        updateHighlight(btnWindow15s, seconds == 15L)
        updateHighlight(btnWindow30s, seconds == 30L)
        updateHighlight(btnWindow45s, seconds == 45L)
        updateHighlight(btnWindow60s, seconds == 60L)
    }

    private fun updateHighlight(btn: Button, isSelected: Boolean) {
        btn.setBackgroundResource(
            if (isSelected) R.drawable.bg_button_primary else R.drawable.bg_preset_chip,
        )
        btn.setTextColor(
            ContextCompat.getColor(
                this,
                if (isSelected) R.color.cg_on_primary else R.color.cg_text_primary,
            ),
        )
    }

    private fun saveSettings() {
        val limitUnit = limitUnits.getOrNull(spnLimitUnit.selectedItemPosition)
        val snoozeUnit = snoozeUnits.getOrNull(spnSnoozeUnit.selectedItemPosition)

        val limitRes = CallPolicyRepository.validateLimitInput(etLimitValue.text.toString(), limitUnit)
        val snoozeRes = CallPolicyRepository.validateSnoozeInput(etSnoozeValue.text.toString(), snoozeUnit)
        val windowRes = CallPolicyRepository.validateWindowSeconds(selectedWindowSeconds)

        if (limitRes !is ValidationResult.Valid ||
            snoozeRes !is ValidationResult.Valid ||
            windowRes !is ValidationResult.Valid
        ) {
            validateAll()
            Toast.makeText(this, "Fix validation errors before saving", Toast.LENGTH_SHORT).show()
            return
        }

        CallPolicyRepository.setProtectionEnabled(swProtectionEnabled.isChecked)
        CallPolicyRepository.updateMaxDuration(limitRes.seconds)
        CallPolicyRepository.updateSnoozeDuration(snoozeRes.seconds)
        CallPolicyRepository.updateConfirmationWindow(windowRes.seconds)
        CallPolicyRepository.setVibrationEnabled(swVibration.isChecked)

        Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
        finish()
    }
}
