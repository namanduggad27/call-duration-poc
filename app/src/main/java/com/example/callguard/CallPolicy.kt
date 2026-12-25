package com.example.callguard

import android.content.Context
import android.content.SharedPreferences
import java.math.BigInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-configurable duration control policy.
 * Strict Constraint: Max call duration cannot exceed 3 hours (180 minutes / 10,800 seconds).
 */
data class CallPolicy(
    val protectionEnabled: Boolean = true, // Global master toggle
    val maxDurationSeconds: Long = 60L, // Initial limit before presence check (default 60s)
    val snoozeDurationSeconds: Long = 60L, // Extension duration after user approves presence
    val confirmationWindowSeconds: Long = 30L, // Time allowed to respond before auto-disconnect
    val vibrationEnabled: Boolean = true,
    val excludedNumbers: Set<String> = emptySet(), // Normalized digit strings excluded from limits
)

enum class DurationUnit(val label: String, val multiplierSeconds: Long) {
    MINUTES("Minutes", 60L),
    HOURS("Hours", 3600L),
    SECONDS("Seconds", 1L),
}

sealed class ValidationResult {
    data class Valid(val seconds: Long) : ValidationResult()
    data class Invalid(val message: String) : ValidationResult()
}

object CallPolicyRepository {
    const val MAX_ALLOWED_DURATION_SECONDS = 3 * 60 * 60L // 3 hours = 10,800 seconds
    const val MIN_ALLOWED_DURATION_SECONDS = 10L // 10 seconds

    const val MAX_ALLOWED_SNOOZE_SECONDS = 60 * 60L // 1 hour max snooze
    const val MIN_ALLOWED_SNOOZE_SECONDS = 10L

    const val MIN_ALLOWED_WINDOW_SECONDS = 10L
    const val MAX_ALLOWED_WINDOW_SECONDS = 120L

    private const val PREFS_NAME = "callguard_policy_prefs"
    private const val KEY_PROTECTION_ENABLED = "protection_enabled"
    private const val KEY_MAX_DURATION = "max_duration_seconds"
    private const val KEY_SNOOZE_DURATION = "snooze_duration_seconds"
    private const val KEY_CONFIRMATION_WINDOW = "confirmation_window_seconds"
    private const val KEY_VIBRATION = "vibration_enabled"
    private const val KEY_EXCLUDED_NUMBERS = "excluded_numbers"

    private var prefs: SharedPreferences? = null

    private val _policyFlow = MutableStateFlow(CallPolicy())
    val policyFlow: StateFlow<CallPolicy> = _policyFlow.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            load()
        }
    }

    fun getPolicy(): CallPolicy = _policyFlow.value

    // ---- Pure Overflow-Safe Validation (unit-tested) ---------------------------------------

    fun parseAndValidateDuration(
        rawInput: String,
        unit: DurationUnit?,
        minSeconds: Long,
        maxSeconds: Long,
        fieldLabel: String,
    ): ValidationResult {
        if (unit == null) {
            return ValidationResult.Invalid("Invalid unit selected for $fieldLabel.")
        }
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return ValidationResult.Invalid("Enter a value for $fieldLabel.")
        }
        val parsed = trimmed.toBigIntegerOrNull()
            ?: return ValidationResult.Invalid("Enter a valid whole number for $fieldLabel.")
        if (parsed <= BigInteger.ZERO) {
            return ValidationResult.Invalid("$fieldLabel must be greater than zero.")
        }

        val maxAllowedBig = BigInteger.valueOf(maxSeconds)
        val minAllowedBig = BigInteger.valueOf(minSeconds)
        val totalBig = parsed.multiply(BigInteger.valueOf(unit.multiplierSeconds))

        if (totalBig > maxAllowedBig) {
            val maxFormatted = formatHuman(maxSeconds)
            return ValidationResult.Invalid("$fieldLabel cannot exceed $maxFormatted.")
        }
        if (totalBig < minAllowedBig) {
            return ValidationResult.Invalid("Minimum $fieldLabel is ${minSeconds}s.")
        }
        return ValidationResult.Valid(totalBig.longValueExact())
    }

    fun validateLimitInput(rawInput: String, unit: DurationUnit?): ValidationResult =
        parseAndValidateDuration(
            rawInput = rawInput,
            unit = unit,
            minSeconds = MIN_ALLOWED_DURATION_SECONDS,
            maxSeconds = MAX_ALLOWED_DURATION_SECONDS,
            fieldLabel = "call limit",
        )

    fun validateSnoozeInput(rawInput: String, unit: DurationUnit?): ValidationResult =
        parseAndValidateDuration(
            rawInput = rawInput,
            unit = unit,
            minSeconds = MIN_ALLOWED_SNOOZE_SECONDS,
            maxSeconds = MAX_ALLOWED_SNOOZE_SECONDS,
            fieldLabel = "snooze duration",
        )

    fun validateWindowSeconds(seconds: Long): ValidationResult = when {
        seconds < MIN_ALLOWED_WINDOW_SECONDS ->
            ValidationResult.Invalid("Minimum wait window is ${MIN_ALLOWED_WINDOW_SECONDS}s.")
        seconds > MAX_ALLOWED_WINDOW_SECONDS ->
            ValidationResult.Invalid("Maximum wait window is ${MAX_ALLOWED_WINDOW_SECONDS}s.")
        else -> ValidationResult.Valid(seconds)
    }

    // ---- Protection Eligibility Rules ------------------------------------------------------

    /**
     * Returns true if automatic duration monitoring and disconnection MUST be bypassed.
     * Emergency calls are ALWAYS excluded regardless of settings.
     */
    fun isCallExempt(
        phoneNumber: String?,
        isEmergency: Boolean,
        perCallProtectionDisabled: Boolean,
        policy: CallPolicy = _policyFlow.value,
    ): Boolean {
        if (isEmergency) return true
        if (!policy.protectionEnabled) return true
        if (perCallProtectionDisabled) return true
        if (!phoneNumber.isNullOrBlank()) {
            val isExcluded = policy.excludedNumbers.any { PiiMasker.numbersMatch(phoneNumber, it) }
            if (isExcluded) return true
        }
        return false
    }

    // ---- Mutations -------------------------------------------------------------------------

    fun setProtectionEnabled(enabled: Boolean) {
        val updated = _policyFlow.value.copy(protectionEnabled = enabled)
        save(updated)
    }

    fun updateMaxDuration(seconds: Long) {
        val clamped = seconds.coerceIn(MIN_ALLOWED_DURATION_SECONDS, MAX_ALLOWED_DURATION_SECONDS)
        save(_policyFlow.value.copy(maxDurationSeconds = clamped))
    }

    fun updateSnoozeDuration(seconds: Long) {
        val clamped = seconds.coerceIn(MIN_ALLOWED_SNOOZE_SECONDS, MAX_ALLOWED_SNOOZE_SECONDS)
        save(_policyFlow.value.copy(snoozeDurationSeconds = clamped))
    }

    fun updateConfirmationWindow(seconds: Long) {
        val clamped = seconds.coerceIn(MIN_ALLOWED_WINDOW_SECONDS, MAX_ALLOWED_WINDOW_SECONDS)
        save(_policyFlow.value.copy(confirmationWindowSeconds = clamped))
    }

    fun setVibrationEnabled(enabled: Boolean) {
        save(_policyFlow.value.copy(vibrationEnabled = enabled))
    }

    fun addExcludedNumber(number: String): Boolean {
        val normalized = PiiMasker.normalizeDigits(number)
        if (normalized.isEmpty()) return false
        val updated = _policyFlow.value.excludedNumbers + normalized
        save(_policyFlow.value.copy(excludedNumbers = updated))
        return true
    }

    fun removeExcludedNumber(number: String) {
        val normalized = PiiMasker.normalizeDigits(number)
        val updated = _policyFlow.value.excludedNumbers.filterNot {
            it == normalized || PiiMasker.numbersMatch(it, normalized)
        }.toSet()
        save(_policyFlow.value.copy(excludedNumbers = updated))
    }

    private fun formatHuman(seconds: Long): String = when {
        seconds % 3600L == 0L -> {
            val hrs = seconds / 3600L
            if (hrs == 1L) "1 hour" else "$hrs hours"
        }
        seconds % 60L == 0L -> {
            val mins = seconds / 60L
            if (mins == 1L) "1 minute" else "$mins minutes"
        }
        else -> "${seconds}s"
    }

    private fun load() {
        val p = prefs ?: return
        val loaded = CallPolicy(
            protectionEnabled = p.getBoolean(KEY_PROTECTION_ENABLED, true),
            maxDurationSeconds = p.getLong(KEY_MAX_DURATION, 60L)
                .coerceIn(MIN_ALLOWED_DURATION_SECONDS, MAX_ALLOWED_DURATION_SECONDS),
            snoozeDurationSeconds = p.getLong(KEY_SNOOZE_DURATION, 60L)
                .coerceIn(MIN_ALLOWED_SNOOZE_SECONDS, MAX_ALLOWED_SNOOZE_SECONDS),
            confirmationWindowSeconds = p.getLong(KEY_CONFIRMATION_WINDOW, 30L)
                .coerceIn(MIN_ALLOWED_WINDOW_SECONDS, MAX_ALLOWED_WINDOW_SECONDS),
            vibrationEnabled = p.getBoolean(KEY_VIBRATION, true),
            excludedNumbers = p.getStringSet(KEY_EXCLUDED_NUMBERS, emptySet())?.toSet() ?: emptySet(),
        )
        _policyFlow.value = loaded
    }

    private fun save(policy: CallPolicy) {
        _policyFlow.value = policy
        prefs?.edit()
            ?.putBoolean(KEY_PROTECTION_ENABLED, policy.protectionEnabled)
            ?.putLong(KEY_MAX_DURATION, policy.maxDurationSeconds)
            ?.putLong(KEY_SNOOZE_DURATION, policy.snoozeDurationSeconds)
            ?.putLong(KEY_CONFIRMATION_WINDOW, policy.confirmationWindowSeconds)
            ?.putBoolean(KEY_VIBRATION, policy.vibrationEnabled)
            ?.putStringSet(KEY_EXCLUDED_NUMBERS, HashSet(policy.excludedNumbers))
            ?.apply()
    }
}
