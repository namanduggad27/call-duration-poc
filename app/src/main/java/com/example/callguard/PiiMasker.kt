package com.example.callguard

/**
 * Masks phone numbers and sensitive numeric sequences before writing or exporting logs.
 */
object PiiMasker {
    // Matches phone-like sequences with 7+ digits (allowing optional leading +, spaces, hyphens, parentheses).
    private val phoneLikeRegex = Regex("""\+?\d[\d\s\-()]{5,}\d""")

    /**
     * Masks a single phone number, retaining only the last 3 digits when long enough.
     */
    fun maskPhoneNumber(number: String?): String {
        val raw = number?.trim().orEmpty()
        if (raw.isEmpty()) return "Unknown"
        val digits = raw.filter { it.isDigit() }
        if (digits.isEmpty()) return "***"
        if (digits.length <= 3) return "***"
        val tail = digits.takeLast(3)
        return "••••$tail"
    }

    /**
     * Redacts phone-like numeric sequences inside free-form log messages.
     * Preserves timestamps like "12:34:56.789" and short numbers (durations/IDs).
     */
    fun redactNumbers(text: String): String {
        return phoneLikeRegex.replace(text) { match ->
            val value = match.value
            val digitCount = value.count { it.isDigit() }
            if (digitCount >= 7) {
                maskPhoneNumber(value)
            } else {
                value
            }
        }
    }

    /**
     * Normalizes a phone number to digits for comparison and exclusion matching.
     */
    fun normalizeDigits(number: String?): String {
        if (number.isNullOrBlank()) return ""
        return number.filter { it.isDigit() }
    }

    /**
     * Matches two phone numbers safely across country-code differences (last 10 digits if >=10).
     */
    fun numbersMatch(a: String?, b: String?): Boolean {
        val da = normalizeDigits(a)
        val db = normalizeDigits(b)
        if (da.isEmpty() || db.isEmpty()) return false
        if (da == db) return true
        return if (da.length >= 10 && db.length >= 10) {
            da.takeLast(10) == db.takeLast(10)
        } else {
            false
        }
    }
}
