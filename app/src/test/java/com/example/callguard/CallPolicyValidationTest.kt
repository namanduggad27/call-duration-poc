package com.example.callguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPolicyValidationTest {

    @Test
    fun rejectsBlankZeroNegativeAndOverflowInputs() {
        assertTrue(CallPolicyRepository.validateLimitInput("", DurationUnit.MINUTES) is ValidationResult.Invalid)
        assertTrue(CallPolicyRepository.validateLimitInput("   ", DurationUnit.SECONDS) is ValidationResult.Invalid)
        assertTrue(CallPolicyRepository.validateLimitInput("0", DurationUnit.MINUTES) is ValidationResult.Invalid)
        assertTrue(CallPolicyRepository.validateLimitInput("-5", DurationUnit.MINUTES) is ValidationResult.Invalid)
        assertTrue(
            CallPolicyRepository.validateLimitInput("99999999999999999999999", DurationUnit.HOURS)
                is ValidationResult.Invalid,
        )
        assertTrue(CallPolicyRepository.validateLimitInput("10", null) is ValidationResult.Invalid)
    }

    @Test
    fun enforcesMinMaxForLimitAndSnooze() {
        assertTrue(CallPolicyRepository.validateLimitInput("9", DurationUnit.SECONDS) is ValidationResult.Invalid)
        assertEquals(
            ValidationResult.Valid(10L),
            CallPolicyRepository.validateLimitInput("10", DurationUnit.SECONDS),
        )
        assertEquals(
            ValidationResult.Valid(10_800L),
            CallPolicyRepository.validateLimitInput("3", DurationUnit.HOURS),
        )
        assertTrue(CallPolicyRepository.validateLimitInput("181", DurationUnit.MINUTES) is ValidationResult.Invalid)

        assertTrue(CallPolicyRepository.validateSnoozeInput("5", DurationUnit.SECONDS) is ValidationResult.Invalid)
        assertEquals(
            ValidationResult.Valid(3_600L),
            CallPolicyRepository.validateSnoozeInput("60", DurationUnit.MINUTES),
        )
        assertTrue(CallPolicyRepository.validateSnoozeInput("61", DurationUnit.MINUTES) is ValidationResult.Invalid)
    }

    @Test
    fun exemptionRulesRespectEmergencyGlobalTogglePerCallAndExclusions() {
        val base = CallPolicy(protectionEnabled = true, excludedNumbers = setOf("9876543210"))

        // Emergency ALWAYS exempt even when protection is ON.
        assertTrue(CallPolicyRepository.isCallExempt("911", isEmergency = true, perCallProtectionDisabled = false, policy = base))
        // Global toggle OFF exempts all.
        assertTrue(
            CallPolicyRepository.isCallExempt(
                "5551234567",
                isEmergency = false,
                perCallProtectionDisabled = false,
                policy = base.copy(protectionEnabled = false),
            ),
        )
        // Per-call pause exempts that call.
        assertTrue(CallPolicyRepository.isCallExempt("5551234567", isEmergency = false, perCallProtectionDisabled = true, policy = base))
        // Country-code formatted excluded number still matches.
        assertTrue(CallPolicyRepository.isCallExempt("+91 98765 43210", isEmergency = false, perCallProtectionDisabled = false, policy = base))
        // Normal protected call is NOT exempt.
        assertFalse(CallPolicyRepository.isCallExempt("+91 11111 22222", isEmergency = false, perCallProtectionDisabled = false, policy = base))
    }
}
