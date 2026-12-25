package com.example.callguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ContactHelperTest {

    @Before
    fun setUp() {
        ContactHelper.clearCache()
    }

    @Test
    fun missingContactIsCachedWithSentinelWithoutCrashing() {
        ContactHelper.putCachedForTest("9998887776", null)
        assertTrue(ContactHelper.hasCacheEntryForTest("9998887776"))
        assertNull(ContactHelper.getCachedContact("9998887776"))
    }

    @Test
    fun savedContactIsReturnedFromCache() {
        ContactHelper.putCachedForTest("+919876543210", ContactHelper.ContactDetails("Alex", null))
        val cached = ContactHelper.getCachedContact("+91 98765-43210")
        assertEquals("Alex", cached?.name)
    }

    @Test
    fun emptyAndSymbolOnlyNumbersDoNotCache() {
        assertNull(ContactHelper.normalizeCacheKey(""))
        assertNull(ContactHelper.normalizeCacheKey("   "))
        assertNull(ContactHelper.normalizeCacheKey("*#"))
        assertNull(ContactHelper.getCachedContact("*#"))
    }

    @Test
    fun clearCacheRemovesEntries() {
        ContactHelper.putCachedForTest("12345", ContactHelper.ContactDetails("Sam", null))
        ContactHelper.clearCache()
        assertFalse(ContactHelper.hasCacheEntryForTest("12345"))
        assertNull(ContactHelper.getCachedContact("12345"))
    }
}
