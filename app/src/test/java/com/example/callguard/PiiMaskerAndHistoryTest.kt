package com.example.callguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PiiMaskerAndHistoryTest {

    @Test
    fun masksPhoneNumbersKeepingOnlyTail() {
        assertEquals("••••210", PiiMasker.maskPhoneNumber("+91 98765 43210"))
        assertEquals("***", PiiMasker.maskPhoneNumber("911"))
        assertEquals("Unknown", PiiMasker.maskPhoneNumber(null))
    }

    @Test
    fun redactsNumbersInFreeFormLogWhilePreservingTimestamps() {
        val raw = "12:34:56.789 [DIAL] Calling +91 98765-43210 (dur=45s)"
        val redacted = PiiMasker.redactNumbers(raw)
        assertTrue(redacted.startsWith("12:34:56.789"))
        assertFalse(redacted.contains("98765"))
        assertTrue(redacted.contains("••••210"))
        assertTrue(redacted.contains("dur=45s"))
    }

    @Test
    fun dedupMatchesAcrossCountryCodeWithinWindow() {
        assertTrue(
            CallHistoryRepository.isDuplicateRecord(
                numA = "+919876543210",
                startA = 100_000L,
                typeA = CallType.OUTGOING,
                numB = "9876543210",
                startB = 108_000L,
                typeB = CallType.OUTGOING,
            ),
        )
        assertFalse(
            CallHistoryRepository.isDuplicateRecord(
                numA = "+919876543210",
                startA = 100_000L,
                typeA = CallType.OUTGOING,
                numB = "9876543210",
                startB = 200_000L,
                typeB = CallType.OUTGOING,
            ),
        )
    }

    @Test
    fun matchesNumbersWithCountryCodeNormalization() {
        assertTrue(PiiMasker.numbersMatch("+91 98765-43210", "9876543210"))
        assertFalse(PiiMasker.numbersMatch("1234567890", "9876543210"))
    }
}
