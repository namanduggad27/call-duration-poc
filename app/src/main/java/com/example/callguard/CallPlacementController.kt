package com.example.callguard

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import androidx.core.content.ContextCompat

sealed class PlacementResult {
    data object HandedOffToTelecom : PlacementResult()
    data object Debounced : PlacementResult()
    data object InvalidNumber : PlacementResult()
    data object RoleNotHeld : PlacementResult()
    data object MissingCallPermission : PlacementResult()
    data class SimUnavailable(val message: String) : PlacementResult()
    data class Failed(val message: String) : PlacementResult()
}

/** Pure debounce helper (unit-tested). */
fun canStartPlacement(
    inFlight: Boolean,
    nowElapsedMs: Long,
    lastAttemptElapsedMs: Long,
    cooldownMs: Long = CallPlacementController.PLACEMENT_COOLDOWN_MS,
): Boolean {
    if (inFlight && nowElapsedMs - lastAttemptElapsedMs < cooldownMs) return false
    return nowElapsedMs - lastAttemptElapsedMs >= cooldownMs
}

/**
 * Central controller for placing outgoing calls.
 * - Prevents duplicate calls when users tap Call rapidly.
 * - Preserves Android's emergency calling flow.
 * - Verifies ROLE_DIALER, CALL_PHONE permission, and selected SIM availability.
 * - Lets Telecom callbacks (POCInCallService.onCallAdded) drive CallActivity launches.
 */
object CallPlacementController {
    const val PLACEMENT_COOLDOWN_MS = 1_500L

    private val lock = Any()
    private var inFlight = false
    private var lastAttemptElapsedMs = -PLACEMENT_COOLDOWN_MS

    fun getAvailableAccounts(context: Context): List<PhoneAccountOption> {
        val hasPhoneState = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE,
        ) == PackageManager.PERMISSION_GRANTED
        val roleHeld = DialerRoleManager(context).isDialerRoleHeld()
        if (!hasPhoneState && !roleHeld) return emptyList()

        return try {
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return emptyList()
            val handles = telecom.callCapablePhoneAccounts
            handles.mapIndexed { idx, handle ->
                val account = try {
                    telecom.getPhoneAccount(handle)
                } catch (_: SecurityException) {
                    null
                }
                val label = account?.label?.toString()?.takeIf { it.isNotBlank() } ?: "Account ${idx + 1}"
                val subText = account?.shortDescription?.toString()?.takeIf { it.isNotBlank() }
                PhoneAccountOption(
                    handle = handle,
                    label = label,
                    subText = subText,
                    isAvailable = account?.isEnabled ?: true,
                )
            }
        } catch (e: SecurityException) {
            CallStateLogger.debug("SIM", "Cannot query calling accounts: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    fun getDeviceDefaultAccount(context: Context): PhoneAccountHandle? {
        return try {
            val telecom = context.getSystemService(TelecomManager::class.java) ?: return null
            telecom.getDefaultOutgoingPhoneAccount("tel")
        } catch (_: SecurityException) {
            null
        }
    }

    fun isEmergencyNumber(number: String): Boolean = try {
        PhoneNumberUtils.isEmergencyNumber(number)
    } catch (_: Exception) {
        false
    }

    fun placeCall(
        context: Context,
        rawNumber: String,
        selectedHandle: PhoneAccountHandle? = null,
        rememberSim: Boolean = false,
    ): PlacementResult {
        val number = rawNumber.trim()
        if (number.isEmpty()) return PlacementResult.InvalidNumber

        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (!canStartPlacement(inFlight, now, lastAttemptElapsedMs)) {
                CallStateLogger.debug("DIAL", "Ignored duplicate rapid call attempt")
                return PlacementResult.Debounced
            }
            inFlight = true
            lastAttemptElapsedMs = now
        }

        try {
            val emergency = isEmergencyNumber(number)
            val telecom = context.getSystemService(TelecomManager::class.java)
                ?: return PlacementResult.Failed("Telecom service unavailable")

            if (!emergency) {
                if (!DialerRoleManager(context).isDialerRoleHeld()) {
                    return PlacementResult.RoleNotHeld
                }
                val hasCallPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CALL_PHONE,
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasCallPerm) {
                    return PlacementResult.MissingCallPermission
                }
            }

            val extras = Bundle()
            if (!emergency && selectedHandle != null) {
                val available = getAvailableAccounts(context)
                val match = available.firstOrNull {
                    AccountIdentity.fromHandle(it.handle) == AccountIdentity.fromHandle(selectedHandle)
                }
                if (available.isNotEmpty() && (match == null || !match.isAvailable)) {
                    return PlacementResult.SimUnavailable("Selected SIM is no longer available.")
                }
                extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, selectedHandle)
                if (rememberSim) {
                    SimPreferenceRepository.rememberSimForContact(number, selectedHandle)
                }
            }

            val uri = Uri.fromParts("tel", number, null)
            CallStateLogger.log(
                "DIAL",
                "Handing outgoing call to Telecom (${PiiMasker.maskPhoneNumber(number)}, emergency=$emergency)",
            )
            // Let Telecom callbacks (POCInCallService.onCallAdded) drive CallActivity launches.
            telecom.placeCall(uri, extras)
            return PlacementResult.HandedOffToTelecom
        } catch (e: SecurityException) {
            CallStateLogger.log("DIAL", "placeCall SecurityException: ${e.javaClass.simpleName}")
            return PlacementResult.MissingCallPermission
        } catch (e: Exception) {
            CallStateLogger.log("DIAL", "placeCall failed: ${e.javaClass.simpleName}")
            return PlacementResult.Failed("Could not place call.")
        } finally {
            synchronized(lock) {
                inFlight = false
            }
        }
    }
}
