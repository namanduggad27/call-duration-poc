package com.example.callguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumberNormalizerTest {

    // Deterministic fake E.164 formatter for pure JVM unit tests (Android PhoneNumberUtils is stubbed in JVM tests).
    private val fakeFormatter: (String, String) -> String? = { raw, iso ->
        val trimmed = raw.trim()
        val digits = trimmed.filter { it.isDigit() }
        when {
            trimmed.startsWith("+") && digits.length >= 10 -> "+$digits"
            iso == "IN" && digits.length == 10 -> "+91$digits"
            iso == "US" && digits.length == 10 -> "+1$digits"
            else -> null
        }
    }

    @Test
    fun isolatesPrivateWithheldAndUnavailableNumbers() {
        assertTrue(PhoneNumberNormalizer.isPrivateOrUnavailable(""))
        assertTrue(PhoneNumberNormalizer.isPrivateOrUnavailable("Unknown"))
        assertTrue(PhoneNumberNormalizer.isPrivateOrUnavailable("Private"))
        assertTrue(PhoneNumberNormalizer.isPrivateOrUnavailable("Private number"))
        assertTrue(PhoneNumberNormalizer.isPrivateOrUnavailable("Withheld"))
        assertTrue(PhoneNumberNormalizer.isPrivateOrUnavailable("Unavailable"))
        assertTrue(PhoneNumberNormalizer.isPrivateOrUnavailable("Anonymous"))

        assertNull(PhoneNumberNormalizer.normalize("Private", "IN", fakeFormatter))
        assertFalse(PhoneNumberNormalizer.matches("Private", "Private", "IN", fakeFormatter))
        assertFalse(PhoneNumberNormalizer.matches("Unknown", "Unknown", "IN", fakeFormatter))
    }

    @Test
    fun normalizesCountryCodesAndRejectsDifferentInternationalNumbersSharingSameLast10Digits() {
        assertEquals("+919876543210", PhoneNumberNormalizer.normalize("98765 43210", "IN", fakeFormatter))
        assertEquals("+919876543210", PhoneNumberNormalizer.normalize("+91 98765-43210", "IN", fakeFormatter))
        assertTrue(PhoneNumberNormalizer.matches("+91 98765-43210", "9876543210", "IN", fakeFormatter))

        // Different country codes sharing the exact same last 10 digits MUST NOT match!
        assertFalse(PhoneNumberNormalizer.matches("+919876543210", "+19876543210", "IN", fakeFormatter))
    }

    @Test
    fun formatsAllTerminationReasons() {
        for (reason in TerminationReason.values()) {
            assertTrue(CallActionHelpers.formatTerminationReason(reason).isNotBlank())
        }
        assertEquals(
            "Auto-ended (no presence response)",
            CallActionHelpers.formatTerminationReason(TerminationReason.PRESENCE_TIMEOUT),
        )
    }

    @Test
    fun grouperNeverMergesPrivateCallersAndUsesStableGroupKeys() {
        val list = listOf(
            CallRecord(callId = "p1", phoneNumber = "Private", callType = CallType.INCOMING, startTimestamp = 300_000L),
            CallRecord(callId = "p2", phoneNumber = "Private", callType = CallType.MISSED, startTimestamp = 250_000L),
            CallRecord(callId = "v1", phoneNumber = "+919876543210", callType = CallType.INCOMING, startTimestamp = 200_000L),
            CallRecord(callId = "v2", phoneNumber = "9876543210", callType = CallType.OUTGOING, startTimestamp = 150_000L),
        )
        val groups = CallHistoryGrouper.groupConsecutive(list) { a, b ->
            PhoneNumberNormalizer.matches(a, b, "IN", fakeFormatter)
        }
        assertEquals(3, groups.size)
        assertEquals("p1", groups[0].groupKey)
        assertEquals(1, groups[0].count)
        assertEquals("p2", groups[1].groupKey)
        assertEquals(1, groups[1].count)
        assertEquals("v1", groups[2].groupKey)
        assertEquals(2, groups[2].count)
    }
}
