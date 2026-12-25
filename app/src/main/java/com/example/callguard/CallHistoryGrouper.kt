package com.example.callguard

enum class HistoryFilter {
    ALL,
    INCOMING,
    OUTGOING,
    MISSED,
}

/**
 * Consecutive group of calls with the same normalized phone number.
 * All original [CallRecord] items are preserved intact for expansion and call details.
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
        val queryDigits = PiiMasker.normalizeDigits(trimmedQuery)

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
                (queryDigits.isNotEmpty() && record.normalizedNumber.contains(queryDigits))
            nameMatch || numberMatch
        }
    }

    /**
     * Groups consecutive records from the same normalized number (or raw number if blank).
     * Expects [records] sorted newest-first. Preserves every original record.
     */
    fun groupConsecutive(records: List<CallRecord>): List<CallHistoryGroup> {
        if (records.isEmpty()) return emptyList()
        val groups = mutableListOf<CallHistoryGroup>()
        var currentKey = groupingIdentity(records.first())
        var bucket = mutableListOf(records.first())
        var groupIndex = 0

        for (i in 1 until records.size) {
            val rec = records[i]
            val key = groupingIdentity(rec)
            if (sameGroupIdentity(currentKey, key)) {
                bucket.add(rec)
            } else {
                groups.add(CallHistoryGroup(groupKey = "${groupIndex++}_$currentKey", records = bucket))
                currentKey = key
                bucket = mutableListOf(rec)
            }
        }
        groups.add(CallHistoryGroup(groupKey = "${groupIndex}_$currentKey", records = bucket))
        return groups
    }

    private fun groupingIdentity(record: CallRecord): String {
        val norm = record.normalizedNumber.ifBlank { PiiMasker.normalizeDigits(record.phoneNumber) }
        return if (norm.isNotEmpty()) norm else record.phoneNumber
    }

    private fun sameGroupIdentity(a: String, b: String): Boolean {
        if (a == b) return true
        return if (a.length >= 10 && b.length >= 10 && a.all { it.isDigit() } && b.all { it.isDigit() }) {
            a.takeLast(10) == b.takeLast(10)
        } else {
            false
        }
    }
}
