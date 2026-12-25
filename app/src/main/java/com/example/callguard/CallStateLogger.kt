package com.example.callguard

import android.telecom.Call
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Pure helpers that turn Telecom integer constants into readable names. */
object CallStateNames {
    fun state(state: Int): String = when (state) {
        Call.STATE_NEW -> "NEW"
        Call.STATE_DIALING -> "DIALING"
        Call.STATE_RINGING -> "RINGING"
        Call.STATE_HOLDING -> "HOLDING"
        Call.STATE_ACTIVE -> "ACTIVE"
        Call.STATE_DISCONNECTED -> "DISCONNECTED"
        Call.STATE_CONNECTING -> "CONNECTING"
        Call.STATE_DISCONNECTING -> "DISCONNECTING"
        Call.STATE_SELECT_PHONE_ACCOUNT -> "SELECT_PHONE_ACCOUNT"
        else -> "UNKNOWN($state)"
    }

    fun direction(direction: Int): String = when (direction) {
        Call.Details.DIRECTION_INCOMING -> "INCOMING"
        Call.Details.DIRECTION_OUTGOING -> "OUTGOING"
        else -> "UNKNOWN"
    }
}

/**
 * Logs call state transitions, disconnect attempts, and protection decisions.
 * Phone numbers and phone-like sequences are masked BEFORE writing to Logcat or memory.
 * Verbose debug logs are gated behind BuildConfig.DEBUG.
 * DTMF digits and contact names must never be passed to this logger.
 */
object CallStateLogger {
    private const val TAG = "CallGuardPOC"
    private const val MAX_LINES = 300

    private val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    /** Logs an operational event; redacts any phone-like numbers before storage or output. */
    @Synchronized
    fun log(tag: String, message: String) {
        val safeMessage = PiiMasker.redactNumbers(message)
        val line = "${formatter.format(Date())} [$tag] $safeMessage"
        if (BuildConfig.DEBUG) {
            Log.i(TAG, line)
        }
        _lines.value = (_lines.value + line).takeLast(MAX_LINES)
    }

    /** Logs a verbose diagnostic message only in debug builds. */
    fun debug(tag: String, message: String) {
        if (!BuildConfig.DEBUG) return
        log(tag, message)
    }

    fun asText(): String = _lines.value.joinToString("\n") { PiiMasker.redactNumbers(it) }

    @Synchronized
    fun clear() {
        _lines.value = emptyList()
    }
}
