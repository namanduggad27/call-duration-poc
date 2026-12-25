package com.example.callguard

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.telecom.PhoneAccountHandle
import org.json.JSONObject

/**
 * Full PhoneAccount identity (ComponentName + id), since id alone is NOT guaranteed unique across accounts.
 */
data class AccountIdentity(
    val componentName: String,
    val id: String,
) {
    fun serialize(): String = "$componentName$SEP$id"

    fun matches(handle: PhoneAccountHandle): Boolean =
        handle.componentName.flattenToString() == componentName && handle.id == id

    companion object {
        private const val SEP = "||"

        fun fromHandle(handle: PhoneAccountHandle): AccountIdentity =
            AccountIdentity(
                componentName = handle.componentName.flattenToString(),
                id = handle.id,
            )

        fun deserialize(raw: String?): AccountIdentity? {
            if (raw.isNullOrBlank()) return null
            val idx = raw.indexOf(SEP)
            if (idx <= 0 || idx + SEP.length >= raw.length) return null
            return AccountIdentity(
                componentName = raw.substring(0, idx),
                id = raw.substring(idx + SEP.length),
            )
        }
    }
}

enum class SimSelectionMode {
    ALWAYS_ASK,
    DEVICE_DEFAULT,
    SPECIFIC,
}

/** Pure SIM selection priority resolver (unit-tested). */
fun resolveSimIdentity(
    manualIdentity: AccountIdentity?,
    rememberedContactIdentity: AccountIdentity?,
    appDefaultMode: SimSelectionMode,
    appDefaultIdentity: AccountIdentity?,
    deviceDefaultIdentity: AccountIdentity?,
    availableEnabledIdentities: Set<AccountIdentity>,
): AccountIdentity? {
    // 1. SIM manually selected for the current call
    if (manualIdentity != null && availableEnabledIdentities.contains(manualIdentity)) {
        return manualIdentity
    }
    // 2. Remembered SIM for the selected contact/number
    if (rememberedContactIdentity != null && availableEnabledIdentities.contains(rememberedContactIdentity)) {
        return rememberedContactIdentity
    }
    // 3. CallGuard's configured default SIM
    if (appDefaultMode == SimSelectionMode.SPECIFIC &&
        appDefaultIdentity != null &&
        availableEnabledIdentities.contains(appDefaultIdentity)
    ) {
        return appDefaultIdentity
    }
    // 4. Device's default calling SIM (only if CallGuard preference permits)
    if (appDefaultMode == SimSelectionMode.DEVICE_DEFAULT &&
        deviceDefaultIdentity != null &&
        availableEnabledIdentities.contains(deviceDefaultIdentity)
    ) {
        return deviceDefaultIdentity
    }
    // 5. Ask the user
    return null
}

/**
 * Persists global default SIM mode and per-contact remembered SIM choices using full AccountIdentity.
 */
object SimPreferenceRepository {
    private const val PREFS_NAME = "callguard_sim_prefs"
    private const val KEY_DEFAULT_MODE = "default_sim_mode"
    private const val KEY_DEFAULT_IDENTITY = "default_sim_identity"
    private const val KEY_CONTACT_SIMS_JSON = "contact_sim_map_json"

    @Volatile
    private var prefs: SharedPreferences? = null

    @Synchronized
    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    fun getDefaultMode(): SimSelectionMode {
        val raw = prefs?.getString(KEY_DEFAULT_MODE, SimSelectionMode.ALWAYS_ASK.name)
        return runCatching { SimSelectionMode.valueOf(raw ?: "") }.getOrDefault(SimSelectionMode.ALWAYS_ASK)
    }

    fun getDefaultIdentity(): AccountIdentity? =
        AccountIdentity.deserialize(prefs?.getString(KEY_DEFAULT_IDENTITY, null))

    fun setDefaultPreference(mode: SimSelectionMode, identity: AccountIdentity? = null) {
        prefs?.edit()
            ?.putString(KEY_DEFAULT_MODE, mode.name)
            ?.putString(KEY_DEFAULT_IDENTITY, if (mode == SimSelectionMode.SPECIFIC) identity?.serialize() else null)
            ?.apply()
    }

    fun getRememberedIdentity(phoneNumber: String?): AccountIdentity? {
        val key = PiiMasker.normalizeDigits(phoneNumber)
        if (key.isEmpty()) return null
        val map = loadContactMap()
        // Match exact normalized digits or last 10 digits for country-code tolerance.
        val exact = map[key]
        if (exact != null) return AccountIdentity.deserialize(exact)
        if (key.length >= 10) {
            val tail = key.takeLast(10)
            val match = map.entries.firstOrNull { (k, _) -> k.length >= 10 && k.takeLast(10) == tail }
            if (match != null) return AccountIdentity.deserialize(match.value)
        }
        return null
    }

    fun rememberSimForContact(phoneNumber: String?, handle: PhoneAccountHandle) {
        val key = PiiMasker.normalizeDigits(phoneNumber)
        if (key.isEmpty()) return
        val map = loadContactMap().toMutableMap()
        map[key] = AccountIdentity.fromHandle(handle).serialize()
        saveContactMap(map)
    }

    fun clearRememberedSim(phoneNumber: String?) {
        val key = PiiMasker.normalizeDigits(phoneNumber)
        if (key.isEmpty()) return
        val map = loadContactMap().toMutableMap()
        map.remove(key)
        saveContactMap(map)
    }

    fun clearAllContactSims() {
        prefs?.edit()?.remove(KEY_CONTACT_SIMS_JSON)?.apply()
    }

    fun resolveHandleForCall(
        phoneNumber: String?,
        manualHandle: PhoneAccountHandle?,
        deviceDefaultHandle: PhoneAccountHandle?,
        availableAccounts: List<PhoneAccountOption>,
    ): PhoneAccountHandle? {
        val enabledByIdentity = availableAccounts
            .filter { it.isAvailable }
            .associateBy { AccountIdentity.fromHandle(it.handle) }
        val chosen = resolveSimIdentity(
            manualIdentity = manualHandle?.let { AccountIdentity.fromHandle(it) },
            rememberedContactIdentity = getRememberedIdentity(phoneNumber),
            appDefaultMode = getDefaultMode(),
            appDefaultIdentity = getDefaultIdentity(),
            deviceDefaultIdentity = deviceDefaultHandle?.let { AccountIdentity.fromHandle(it) },
            availableEnabledIdentities = enabledByIdentity.keys,
        )
        return chosen?.let { enabledByIdentity[it]?.handle }
    }

    fun toHandle(identity: AccountIdentity): PhoneAccountHandle? {
        val component = ComponentName.unflattenFromString(identity.componentName) ?: return null
        return PhoneAccountHandle(component, identity.id)
    }

    private fun loadContactMap(): Map<String, String> {
        val raw = prefs?.getString(KEY_CONTACT_SIMS_JSON, null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val result = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (v.isNotBlank()) result[k] = v
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun saveContactMap(map: Map<String, String>) {
        val obj = JSONObject()
        for ((k, v) in map) {
            obj.put(k, v)
        }
        prefs?.edit()?.putString(KEY_CONTACT_SIMS_JSON, obj.toString())?.apply()
    }
}
