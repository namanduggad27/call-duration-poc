package com.example.callguard

/**
 * Pure T9 keypad matcher mapping letters to digits (2-9):
 *   A-C -> 2, D-F -> 3, G-I -> 4, J-L -> 5, M-O -> 6, P-S -> 7, T-V -> 8, W-Z -> 9
 */
object T9Matcher {

    fun toT9Digits(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text.uppercase()) {
            val mapped = when (ch) {
                'A', 'B', 'C' -> '2'
                'D', 'E', 'F' -> '3'
                'G', 'H', 'I' -> '4'
                'J', 'K', 'L' -> '5'
                'M', 'N', 'O' -> '6'
                'P', 'Q', 'R', 'S' -> '7'
                'T', 'U', 'V' -> '8'
                'W', 'X', 'Y', 'Z' -> '9'
                in '0'..'9' -> ch
                else -> ' '
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    /**
     * Returns true if [digitQuery] matches the contact's phone number digits OR
     * matches the T9 sequence of the full name or any individual word in the name.
     */
    fun matches(digitQuery: String, name: String, phoneNumber: String): Boolean {
        val q = digitQuery.filter { it.isDigit() }
        if (q.isEmpty()) return false

        val phoneDigits = PiiMasker.normalizeDigits(phoneNumber)
        if (phoneDigits.contains(q)) return true

        val t9Name = toT9Digits(name)
        val compactName = t9Name.replace(" ", "")
        if (compactName.startsWith(q)) return true

        val words = t9Name.split(' ').filter { it.isNotEmpty() }
        return words.any { it.startsWith(q) }
    }

    fun filterContacts(
        digitQuery: String,
        contacts: List<ContactHelper.ContactItem>,
        limit: Int = 6,
    ): List<ContactHelper.ContactItem> {
        val q = digitQuery.filter { it.isDigit() }
        if (q.isEmpty()) return emptyList()
        return contacts.asSequence()
            .filter { matches(q, it.name, it.phoneNumber) }
            .take(limit)
            .toList()
    }
}
