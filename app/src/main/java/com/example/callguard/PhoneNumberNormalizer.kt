package com.example.callguard

import android.content.Context
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * Country-aware E.164 phone-number normalizer shared across:
 * - Call history & grouping
 * - Contact lookup cache keys
 * - Automatic Call Ending List matching
 * - Remembered SIM preferences
 *
 * Isolates private, withheld, and unavailable numbers so they are NEVER grouped together.
 */
object PhoneNumberNormalizer {

    @Volatile
    private var defaultCountryIso: String = Locale.getDefault().country.uppercase(Locale.US).ifBlank { "US" }

    private val privateLabels = setOf(
        "unknown",
        "private",
        "private number",
        "withheld",
        "unavailable",
        "anonymous",
        "restricted",
        "hidden",
        "no caller id",
    )

    fun init(context: Context) {
        val tm = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val networkIso = tm?.networkCountryIso?.trim()?.uppercase(Locale.US).orEmpty()
        val simIso = tm?.simCountryIso?.trim()?.uppercase(Locale.US).orEmpty()
        val localeIso = Locale.getDefault().country.trim().uppercase(Locale.US)
        defaultCountryIso = when {
            networkIso.length == 2 -> networkIso
            simIso.length == 2 -> simIso
            localeIso.length == 2 -> localeIso
            else -> "US"
        }
    }

    /** Returns true for blank, private, withheld, unavailable, or non-dialable identifiers. */
    fun isPrivateOrUnavailable(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        if (privateLabels.contains(trimmed.lowercase(Locale.US))) return true
        return trimmed.none { it.isDigit() }
    }

    /**
     * Pure country-aware normalizer (E.164 when possible).
     * Returns null for private/withheld/unavailable numbers so callers never merge them.
     * Pass [e164Formatter] in pure JVM unit tests where Android's PhoneNumberUtils is stubbed.
     */
    fun normalize(
        raw: String?,
        countryIso: String = defaultCountryIso,
        e164Formatter: (String, String) -> String? = ::formatToE164Safe,
    ): String? {
        if (isPrivateOrUnavailable(raw)) return null
        val trimmed = raw!!.trim()

        // Preserve explicit international prefix even if formatter returns null in tests.
        val formatted = try {
            e164Formatter(trimmed, countryIso)
        } catch (_: Exception) {
            null
        }
        if (!formatted.isNullOrBlank()) {
            return formatted
        }

        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        return if (hasPlus) "+$digits" else digits
    }

    /**
     * Strict country-aware comparison:
     * - Never matches private/withheld/unavailable numbers.
     * - Prefers exact E.164 equality.
     * - Never blindly merges two different international (+country) numbers that share the same last 10 digits.
     */
    fun matches(
        a: String?,
        b: String?,
        countryIso: String = defaultCountryIso,
        e164Formatter: (String, String) -> String? = ::formatToE164Safe,
    ): Boolean {
        val na = normalize(a, countryIso, e164Formatter) ?: return false
        val nb = normalize(b, countryIso, e164Formatter) ?: return false
        if (na == nb) return true

        // If BOTH numbers have explicit E.164/international country prefixes and differ, they MUST NOT match.
        if (na.startsWith("+") && nb.startsWith("+")) {
            return false
        }

        // Only allow controlled national fallback when ONE lacks a country prefix and countryIso is valid,
        // AND the formatter couldn't already convert it to E.164.
        val da = na.filter { it.isDigit() }
        val db = nb.filter { it.isDigit() }
        if (da == db) return true

        return false
    }

    private fun formatToE164Safe(raw: String, countryIso: String): String? {
        if (countryIso.length != 2) return null
        return PhoneNumberUtils.formatNumberToE164(raw, countryIso)
    }
}
