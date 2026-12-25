package com.example.callguard

import org.junit.Assert.assertEquals
import org.junit.Test

class Phase2EPreferencesTest {

    @Test
    fun parsesThemeModeWithSafeLightDefault() {
        assertEquals(ThemeMode.LIGHT, AppPreferences.parseThemeMode("LIGHT"))
        assertEquals(ThemeMode.DARK, AppPreferences.parseThemeMode("DARK"))
        assertEquals(ThemeMode.SYSTEM, AppPreferences.parseThemeMode("SYSTEM"))
        assertEquals(ThemeMode.LIGHT, AppPreferences.parseThemeMode(null))
        assertEquals(ThemeMode.LIGHT, AppPreferences.parseThemeMode("INVALID"))
    }

    @Test
    fun parsesLaunchScreenWithSafeKeypadDefault() {
        assertEquals(LaunchScreen.HOME, AppPreferences.parseLaunchScreen("HOME"))
        assertEquals(LaunchScreen.KEYPAD, AppPreferences.parseLaunchScreen("KEYPAD"))
        assertEquals(LaunchScreen.CONTACTS, AppPreferences.parseLaunchScreen("CONTACTS"))
        assertEquals(LaunchScreen.KEYPAD, AppPreferences.parseLaunchScreen(null))
        assertEquals(LaunchScreen.KEYPAD, AppPreferences.parseLaunchScreen("UNKNOWN"))
    }
}
