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
    fun optInMonitoringOnlyProtectsExplicitlyEnabledNumbers() {
        val policy = CallPolicy(protectionEnabled = true)
        val enabled = setOf("+919876543210")

        // Unselected number -> EXEMPT (not monitored!)
        assertTrue(
            CallPolicyRepository.isCallExempt(
                phoneNumber = "+911111122222",
                isEmergency = false,
                perCallProtectionDisabled = false,
                policy = policy,
                enabledNumbers = enabled,
            ),
        )
        // Explicitly enabled number -> NOT exempt (monitored!)
        assertFalse(
            CallPolicyRepository.isCallExempt(
                phoneNumber = "+919876543210",
                isEmergency = false,
                perCallProtectionDisabled = false,
                policy = policy,
                enabledNumbers = enabled,
            ),
        )
        // Emergency call -> ALWAYS exempt even if present in set
        assertTrue(
            CallPolicyRepository.isCallExempt(
                phoneNumber = "+919876543210",
                isEmergency = true,
                perCallProtectionDisabled = false,
                policy = policy,
                enabledNumbers = enabled,
            ),
        )
        // Master switch OFF -> exempt
        assertTrue(
            CallPolicyRepository.isCallExempt(
                phoneNumber = "+919876543210",
                isEmergency = false,
                perCallProtectionDisabled = false,
                policy = policy.copy(protectionEnabled = false),
                enabledNumbers = enabled,
            ),
        )
        // Per-call pause -> exempt
        assertTrue(
            CallPolicyRepository.isCallExempt(
                phoneNumber = "+919876543210",
                isEmergency = false,
                perCallProtectionDisabled = true,
                policy = policy,
                enabledNumbers = enabled,
            ),
        )
        // Private / withheld number -> ALWAYS exempt
        assertTrue(
            CallPolicyRepository.isCallExempt(
                phoneNumber = "Private number",
                isEmergency = false,
                perCallProtectionDisabled = false,
                policy = policy,
                enabledNumbers = enabled,
            ),
        )
    }
}
