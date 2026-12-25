package com.example.callguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase2DT9Test {

    @Test
    fun mapsNamesToExactT9Sequences() {
        assertEquals("666", T9Matcher.toT9Digits("Mom"))
        assertEquals("62626", T9Matcher.toT9Digits("Manan"))
        assertEquals("622", T9Matcher.toT9Digits("Maa"))
        assertEquals("7272", T9Matcher.toT9Digits("Papa"))
    }

    @Test
    fun typing626MatchesMananOnlyNotMomMaaOrPapa() {
        assertTrue(T9Matcher.matches("626", "Manan", "9999999999"))
        assertFalse(T9Matcher.matches("626", "Mom", "9999999999"))
        assertFalse(T9Matcher.matches("626", "Maa", "9999999999"))
        assertFalse(T9Matcher.matches("626", "Papa", "9999999999"))
    }

    @Test
    fun matchesIndividualWordsAndPhoneDigits() {
        assertTrue(T9Matcher.matches("5246", "Lakshya Jain", "8888888888")) // Jain = 5246
        assertTrue(T9Matcher.matches("4321", "Unrelated Name", "+91 98765-43210"))
        assertFalse(T9Matcher.matches("", "Manan", "9876543210"))
        assertFalse(T9Matcher.matches("*#", "Manan", "9876543210"))
    }

    @Test
    fun filterContactsReturnsMatchesWithinLimit() {
        val contacts = listOf(
            ContactHelper.ContactItem("1", "Mom", "1111111111"),
            ContactHelper.ContactItem("2", "Manan", "2222222222"),
            ContactHelper.ContactItem("3", "Maa", "3333333333"),
            ContactHelper.ContactItem("4", "Papa", "4444444444"),
        )
        val result = T9Matcher.filterContacts("626", contacts)
        assertEquals(listOf("Manan"), result.map { it.name })
    }
}
