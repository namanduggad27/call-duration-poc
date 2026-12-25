package com.example.callguard

enum class HistoryFilter {
    ALL,
    INCOMING,
    OUTGOING,
    MISSED,
}

/**
 * Consecutive group of calls with the same country-aware normalized caller identity.
 * Private / withheld / unavailable callers are NEVER merged into the same group.
 * [groupKey] is stable (derived from the represented call's callId) for RecyclerView safety.
 */
data class CallHistoryGroup(
    val groupKey: String,
    val records: List<CallRecord>,
) {
    val latest: CallRecord get() = records.first()
    val count: Int get() = records.size
    val isGroup: Boolean get() = records.size > 1
}

object CallHistoryGrouper {

    fun filterRecords(
        records: List<CallRecord>,
        filter: HistoryFilter,
        query: String = "",
        contactNameResolver: (String) -> String? = { null },
    ): List<CallRecord> {
        val trimmedQuery = query.trim().lowercase()
        val queryDigits = trimmedQuery.filter { it.isDigit() }

        return records.filter { record ->
            val matchesFilter = when (filter) {
                HistoryFilter.ALL -> true
                HistoryFilter.INCOMING -> record.callType == CallType.INCOMING
                HistoryFilter.OUTGOING -> record.callType == CallType.OUTGOING
                HistoryFilter.MISSED ->
                    record.callType == CallType.MISSED || record.callType == CallType.REJECTED
            }
            if (!matchesFilter) return@filter false
            if (trimmedQuery.isEmpty()) return@filter true

            val nameMatch = contactNameResolver(record.phoneNumber)
                ?.lowercase()
                ?.contains(trimmedQuery) == true
            val numberMatch = record.phoneNumber.lowercase().contains(trimmedQuery) ||
                (queryDigits.isNotEmpty() && record.phoneNumber.filter { it.isDigit() }.contains(queryDigits))
            nameMatch || numberMatch
        }
    }

    /**
     * Groups consecutive records from the same country-aware normalized phone number.
     * Private / withheld / unavailable numbers always remain standalone entries.
     * Expects [records] sorted newest-first. Preserves every original record.
     */
    fun groupConsecutive(
        records: List<CallRecord>,
        matcher: (String, String) -> Boolean = { a, b -> PhoneNumberNormalizer.matches(a, b) },
    ): List<CallHistoryGroup> {
        if (records.isEmpty()) return emptyList()
        val groups = mutableListOf<CallHistoryGroup>()
        var bucket = mutableListOf(records.first())

        for (i in 1 until records.size) {
            val prev = bucket.last()
            val curr = records[i]
            val canGroup = !PhoneNumberNormalizer.isPrivateOrUnavailable(prev.phoneNumber) &&
                !PhoneNumberNormalizer.isPrivateOrUnavailable(curr.phoneNumber) &&
                matcher(prev.phoneNumber, curr.phoneNumber)
            if (canGroup) {
                bucket.add(curr)
            } else {
                groups.add(CallHistoryGroup(groupKey = bucket.first().callId, records = bucket))
                bucket = mutableListOf(curr)
            }
        }
        groups.add(CallHistoryGroup(groupKey = bucket.first().callId, records = bucket))
        return groups
    }
}
