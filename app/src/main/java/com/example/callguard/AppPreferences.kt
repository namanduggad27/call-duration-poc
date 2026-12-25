package com.example.callguard

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate

enum class ThemeMode(val nightMode: Int, val label: String) {
    LIGHT(AppCompatDelegate.MODE_NIGHT_NO, "Light"),
    DARK(AppCompatDelegate.MODE_NIGHT_YES, "Dark"),
    SYSTEM(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, "System"),
}

enum class LaunchScreen(val label: String) {
    HOME("Home"),
    KEYPAD("Keypad"),
    CONTACTS("Contacts"),
}

object AppPreferences {
    private const val PREFS_NAME = "callguard_app_prefs"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_LAUNCH_SCREEN = "launch_screen"

    @Volatile
    private var prefs: SharedPreferences? = null

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    fun getThemeMode(): ThemeMode =
        parseThemeMode(prefs?.getString(KEY_THEME_MODE, ThemeMode.LIGHT.name))

    fun setThemeMode(mode: ThemeMode) {
        prefs?.edit()?.putString(KEY_THEME_MODE, mode.name)?.apply()
        AppCompatDelegate.setDefaultNightMode(mode.nightMode)
    }

    fun applySavedTheme() {
        AppCompatDelegate.setDefaultNightMode(getThemeMode().nightMode)
    }

    fun getLaunchScreen(): LaunchScreen =
        parseLaunchScreen(prefs?.getString(KEY_LAUNCH_SCREEN, LaunchScreen.KEYPAD.name))

    fun setLaunchScreen(screen: LaunchScreen) {
        prefs?.edit()?.putString(KEY_LAUNCH_SCREEN, screen.name)?.apply()
    }

    // Pure helpers (unit-tested)
    fun parseThemeMode(raw: String?): ThemeMode =
        runCatching { ThemeMode.valueOf(raw ?: "") }.getOrDefault(ThemeMode.LIGHT)

    fun parseLaunchScreen(raw: String?): LaunchScreen =
        runCatching { LaunchScreen.valueOf(raw ?: "") }.getOrDefault(LaunchScreen.KEYPAD)
}
