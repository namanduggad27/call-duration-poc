package com.example.callguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2CHistoryTest {

    private fun rec(
        id: String,
        number: String,
        type: CallType,
        start: Long,
        reason: TerminationReason = TerminationReason.UNKNOWN,
        sysId: String? = null,
    ) = CallRecord(
        callId = id,
        phoneNumber = number,
        callType = type,
        startTimestamp = start,
        endTimestamp = start + 10_000L,
        durationSeconds = 10L,
        terminationReason = reason,
        normalizedNumber = PiiMasker.normalizeDigits(number),
        systemCallLogId = sysId,
    )

    @Test
    fun groupsOnlyConsecutiveCallsFromSameNumberPreservingAllRecords() {
        val fakeE164: (String, String) -> String? = { raw, _ ->
            val d = raw.filter { it.isDigit() }
            when {
                raw.trim().startsWith("+") && d.length >= 10 -> "+$d"
                d.length == 10 -> "+91$d"
                else -> null
            }
        }
        val list = listOf(
            rec("1", "+91 98765 43210", CallType.MISSED, 300_000L),
            rec("2", "9876543210", CallType.INCOMING, 250_000L),
            rec("3", "5551112222", CallType.OUTGOING, 200_000L),
            rec("4", "9876543210", CallType.OUTGOING, 150_000L),
        )
        val grouped = CallHistoryGrouper.groupConsecutive(list) { a, b ->
            PhoneNumberNormalizer.matches(a, b, "IN", fakeE164)
        }
        assertEquals(3, grouped.size)
        assertTrue(grouped[0].isGroup)
        assertEquals(2, grouped[0].count)
        assertEquals(listOf("1", "2"), grouped[0].records.map { it.callId })
        assertFalse(grouped[1].isGroup)
        assertEquals("3", grouped[1].latest.callId)
        assertEquals("4", grouped[2].latest.callId)
    }

    @Test
    fun filtersByTypeAndSearchQuery() {
        val list = listOf(
            rec("1", "9876543210", CallType.INCOMING, 300_000L),
            rec("2", "9876543210", CallType.OUTGOING, 200_000L),
            rec("3", "5551112222", CallType.MISSED, 100_000L),
            rec("4", "5559990000", CallType.REJECTED, 50_000L),
        )
        assertEquals(4, CallHistoryGrouper.filterRecords(list, HistoryFilter.ALL).size)
        assertEquals(1, CallHistoryGrouper.filterRecords(list, HistoryFilter.INCOMING).size)
        assertEquals(1, CallHistoryGrouper.filterRecords(list, HistoryFilter.OUTGOING).size)
        assertEquals(2, CallHistoryGrouper.filterRecords(list, HistoryFilter.MISSED).size)

        val names = mapOf("9876543210" to "Vanita Masi")
        val byName = CallHistoryGrouper.filterRecords(list, HistoryFilter.ALL, "vanita") { names[it] }
        assertEquals(2, byName.size)
        val byDigits = CallHistoryGrouper.filterRecords(list, HistoryFilter.ALL, "1112")
        assertEquals(listOf("3"), byDigits.map { it.callId })
    }

    @Test
    fun suppressionKeysIncludeLocalAndSystemIdentities() {
        val r = rec("sys_42", "9876543210", CallType.MISSED, 100_000L, sysId = "42")
        val keys = CallHistoryRepository.buildSuppressionKeys(r)
        assertTrue(keys.contains("sys_42"))
        assertTrue(keys.contains("42"))
    }
}
