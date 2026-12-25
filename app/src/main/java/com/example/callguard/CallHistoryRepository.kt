package com.example.callguard

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.provider.CallLog
import android.telecom.Call
import androidx.core.content.ContextCompat
import com.example.callguard.db.CallGuardDatabase
import com.example.callguard.db.CallRecordDao
import com.example.callguard.db.CallRecordEntity
import com.example.callguard.db.SuppressedRecordEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray

/**
 * Facade over Room Database v2 for structured call history persistence.
 * - Preserves legacy JSON history via one-time idempotent migration.
 * - Backfills normalized_number for upgraded v1 rows.
 * - Uses identity-based deduplication (system_call_log_id + suppression table + time window).
 * - Deleting a local record never alters Android's system CallLog.
 */
object CallHistoryRepository {
    private const val PREFS_NAME = "callguard_history_prefs"
    private const val KEY_LEGACY_HISTORY = "call_history_json"
    private const val KEY_MIGRATED_TO_ROOM = "migrated_to_room_v1"
    private const val KEY_LAST_CLEARED_MS = "last_cleared_at_ms"
    private const val DEDUP_WINDOW_MS = 15_000L

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var dao: CallRecordDao? = null

    @Volatile
    private var observing = false

    private val _historyFlow = MutableStateFlow<List<CallRecord>>(emptyList())
    val historyFlow: StateFlow<List<CallRecord>> = _historyFlow.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        val appContext = context.applicationContext
        if (prefs == null) {
            prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
        if (dao == null) {
            dao = CallGuardDatabase.getInstance(appContext).callRecordDao()
        }
        if (!observing) {
            observing = true
            val currentDao = dao ?: return
            repoScope.launch {
                migrateLegacyJsonIfNeeded(currentDao)
                backfillNormalizedNumbers(currentDao)
                currentDao.observeAll().collect { entities ->
                    _historyFlow.value = entities.map { it.toDomain() }
                }
            }
        }
    }

    /**
     * Imports recent device CallLog records ONLY when CallGuard holds ROLE_DIALER
     * and READ_CALL_LOG permission is granted (Play Console default-handler compliance).
     */
    fun syncDeviceCallLog(context: Context) {
        val appContext = context.applicationContext
        init(appContext)
        val currentDao = dao ?: return

        val roleHeld = DialerRoleManager(appContext).isDialerRoleHeld()
        val hasPerm = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CALL_LOG,
        ) == PackageManager.PERMISSION_GRANTED
        if (!roleHeld || !hasPerm) {
            CallStateLogger.debug(
                "HISTORY",
                "System CallLog sync skipped (roleHeld=$roleHeld readCallLog=$hasPerm)",
            )
            return
        }

        val lastClearedAt = prefs?.getLong(KEY_LAST_CLEARED_MS, 0L) ?: 0L
        repoScope.launch {
            try {
                val suppressedKeys = currentDao.getAllSuppressedKeys().toHashSet()
                val uri = CallLog.Calls.CONTENT_URI
                val projection = arrayOf(
                    CallLog.Calls._ID,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION,
                )
                val toInsert = mutableListOf<CallRecordEntity>()
                appContext.contentResolver.query(
                    uri,
                    projection,
                    null,
                    null,
                    "${CallLog.Calls.DATE} DESC LIMIT 100",
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(CallLog.Calls._ID)
                    val numIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
                    val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
                    val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
                    val durIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)

                    while (cursor.moveToNext()) {
                        val date = if (dateIdx != -1) cursor.getLong(dateIdx) else continue
                        if (date <= lastClearedAt) continue

                        val sysId = if (idIdx != -1) cursor.getString(idIdx) else date.toString()
                        val recordKey = "sys_$sysId"
                        if (suppressedKeys.contains(recordKey) || suppressedKeys.contains(sysId)) {
                            continue
                        }
                        if (currentDao.findBySystemCallLogId(sysId) != null) {
                            continue
                        }

                        val rawNum = if (numIdx != -1) cursor.getString(numIdx) ?: "Unknown" else "Unknown"
                        val rawType = if (typeIdx != -1) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE
                        val duration = if (durIdx != -1) cursor.getLong(durIdx).coerceAtLeast(0L) else 0L
                        val mappedType = mapSystemCallType(rawType)

                        val existingNearby = currentDao.getInTimeWindow(
                            date - DEDUP_WINDOW_MS,
                            date + DEDUP_WINDOW_MS,
                        )
                        val isDuplicate = existingNearby.any {
                            isDuplicateRecord(
                                numA = it.phoneNumber,
                                startA = it.startTimestamp,
                                typeA = runCatching { CallType.valueOf(it.callType) }.getOrDefault(CallType.UNKNOWN),
                                numB = rawNum,
                                startB = date,
                                typeB = mappedType,
                            )
                        }
                        if (isDuplicate) continue

                        val connectedTs = if (duration > 0L) date else null
                        val endTs = date + (duration * 1000L)
                        val termReason = when (mappedType) {
                            CallType.MISSED -> TerminationReason.MISSED
                            CallType.REJECTED -> TerminationReason.REJECTED
                            else -> TerminationReason.UNKNOWN
                        }
                        toInsert.add(
                            CallRecordEntity.fromDomain(
                                CallRecord(
                                    callId = recordKey,
                                    phoneNumber = rawNum,
                                    callType = mappedType,
                                    startTimestamp = date,
                                    connectedTimestamp = connectedTs,
                                    endTimestamp = endTs,
                                    durationSeconds = duration,
                                    terminationReason = termReason,
                                    simAccount = null,
                                    snoozeCount = 0,
                                    protectionEnabled = false,
                                    normalizedNumber = PiiMasker.normalizeDigits(rawNum),
                                    systemCallLogId = sysId,
                                ),
                            ),
                        )
                    }
                }
                if (toInsert.isNotEmpty()) {
                    currentDao.insertAllIgnore(toInsert)
                    CallStateLogger.debug("HISTORY", "Imported ${toInsert.size} system call log entries")
                }
            } catch (e: Exception) {
                CallStateLogger.log("HISTORY", "System CallLog sync failed: ${e.javaClass.simpleName}")
            }
        }
    }

    fun addRecord(record: CallRecord) {
        val currentDao = dao ?: run {
            CallStateLogger.log("HISTORY", "Cannot save call record: repository not initialized")
            return
        }
        repoScope.launch {
            try {
                currentDao.upsert(CallRecordEntity.fromDomain(record))
                CallStateLogger.log(
                    "HISTORY",
                    "Saved call ${PiiMasker.maskPhoneNumber(record.phoneNumber)} " +
                        "type=${record.callType} dur=${record.durationSeconds}s reason=${record.terminationReason}",
                )
            } catch (e: Exception) {
                CallStateLogger.log("HISTORY", "Failed saving call record: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Deletes a single call record from CallGuard's local DB ONLY and records a suppression key
     * so future system CallLog syncs do not re-import it. Android's system CallLog is untouched.
     */
    fun deleteRecord(record: CallRecord) {
        val currentDao = dao ?: return
        val now = System.currentTimeMillis()
        repoScope.launch {
            try {
                currentDao.deleteById(record.callId)
                currentDao.suppressRecord(SuppressedRecordEntity(record.callId, now))
                record.systemCallLogId?.let { sysId ->
                    currentDao.suppressRecord(SuppressedRecordEntity(sysId, now))
                    currentDao.suppressRecord(SuppressedRecordEntity("sys_$sysId", now))
                }
                CallStateLogger.log("HISTORY", "Deleted local call record")
            } catch (e: Exception) {
                CallStateLogger.log("HISTORY", "Failed deleting call record: ${e.javaClass.simpleName}")
            }
        }
    }

    fun clear() {
        val currentDao = dao
        val now = System.currentTimeMillis()
        prefs?.edit()?.putLong(KEY_LAST_CLEARED_MS, now)?.apply()
        if (currentDao != null) {
            repoScope.launch {
                currentDao.clearAll()
                CallStateLogger.log("HISTORY", "Cleared local call history")
            }
        } else {
            _historyFlow.value = emptyList()
        }
    }

    // ---- Pure Helpers (unit-tested) --------------------------------------------------------

    fun mapSystemCallType(systemType: Int): CallType = when (systemType) {
        CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
        CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
        CallLog.Calls.MISSED_TYPE -> CallType.MISSED
        CallLog.Calls.REJECTED_TYPE -> CallType.REJECTED
        else -> CallType.UNKNOWN
    }

    fun mapLegacyDirectionToCallType(direction: Int): CallType = when (direction) {
        Call.Details.DIRECTION_INCOMING -> CallType.INCOMING
        Call.Details.DIRECTION_OUTGOING -> CallType.OUTGOING
        else -> CallType.UNKNOWN
    }

    fun isDuplicateRecord(
        numA: String,
        startA: Long,
        typeA: CallType,
        numB: String,
        startB: Long,
        typeB: CallType,
        windowMs: Long = DEDUP_WINDOW_MS,
        matcher: (String, String) -> Boolean = { a, b -> PhoneNumberNormalizer.matches(a, b) },
    ): Boolean {
        if (kotlin.math.abs(startA - startB) > windowMs) return false
        if (PhoneNumberNormalizer.isPrivateOrUnavailable(numA) ||
            PhoneNumberNormalizer.isPrivateOrUnavailable(numB)
        ) {
            return false
        }
        val sameNumber = numA == numB || matcher(numA, numB)
        if (!sameNumber) return false
        return typeA == typeB
    }

    /** Returns all local records matching any of the provided phone numbers (country-aware). */
    fun filterRecordsForNumbers(
        allRecords: List<CallRecord>,
        numbers: Collection<String>,
    ): List<CallRecord> {
        val dialable = numbers.filterNot { PhoneNumberNormalizer.isPrivateOrUnavailable(it) }
        if (dialable.isEmpty()) return emptyList()
        return allRecords.filter { rec ->
            !PhoneNumberNormalizer.isPrivateOrUnavailable(rec.phoneNumber) &&
                dialable.any { target -> PhoneNumberNormalizer.matches(rec.phoneNumber, target) }
        }
    }

    fun buildSuppressionKeys(record: CallRecord): Set<String> = buildSet {
        add(record.callId)
        record.systemCallLogId?.let {
            add(it)
            add("sys_$it")
        }
    }

    // ---- Maintenance & Legacy Migration ----------------------------------------------------

    private suspend fun backfillNormalizedNumbers(currentDao: CallRecordDao) {
        try {
            val missing = currentDao.getMissingNormalized()
            for (entity in missing) {
                val normalized = PiiMasker.normalizeDigits(entity.phoneNumber)
                if (normalized.isNotEmpty()) {
                    currentDao.upsert(entity.copy(normalizedNumber = normalized))
                }
            }
        } catch (_: Exception) {}
    }

    private suspend fun migrateLegacyJsonIfNeeded(currentDao: CallRecordDao) {
        val p = prefs ?: return
        if (p.getBoolean(KEY_MIGRATED_TO_ROOM, false)) return

        val raw = p.getString(KEY_LEGACY_HISTORY, null)
        if (!raw.isNullOrBlank()) {
            try {
                val migrated = parseLegacyJson(raw)
                if (migrated.isNotEmpty()) {
                    currentDao.insertAllIgnore(migrated.map { CallRecordEntity.fromDomain(it) })
                    CallStateLogger.log("HISTORY", "Migrated ${migrated.size} legacy call records to Room")
                }
            } catch (e: Exception) {
                CallStateLogger.log("HISTORY", "Legacy history migration error: ${e.javaClass.simpleName}")
                return
            }
        }
        p.edit()
            .putBoolean(KEY_MIGRATED_TO_ROOM, true)
            .remove(KEY_LEGACY_HISTORY)
            .apply()
    }

    fun parseLegacyJson(rawJson: String): List<CallRecord> {
        val array = JSONArray(rawJson)
        val list = ArrayList<CallRecord>(array.length())
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: "legacy_$i"
            val phone = obj.optString("phoneNumber", "Unknown")
            val direction = obj.optInt("direction", Call.Details.DIRECTION_UNKNOWN)
            val timestampMs = obj.optLong("timestampMs", 0L)
            val durationSec = obj.optLong("durationSeconds", 0L).coerceAtLeast(0L)
            val autoDisc = obj.optBoolean("autoDisconnected", false)
            val startMs = if (durationSec > 0L && timestampMs > durationSec * 1000L) {
                timestampMs - (durationSec * 1000L)
            } else {
                timestampMs
            }
            list.add(
                CallRecord(
                    callId = id,
                    phoneNumber = phone,
                    callType = mapLegacyDirectionToCallType(direction),
                    startTimestamp = startMs,
                    connectedTimestamp = if (durationSec > 0L) startMs else null,
                    endTimestamp = timestampMs,
                    durationSeconds = durationSec,
                    terminationReason = if (autoDisc) TerminationReason.PRESENCE_TIMEOUT else TerminationReason.UNKNOWN,
                    simAccount = null,
                    snoozeCount = 0,
                    protectionEnabled = false,
                    normalizedNumber = PiiMasker.normalizeDigits(phone),
                    systemCallLogId = if (id.startsWith("sys_")) id.removePrefix("sys_") else null,
                ),
            )
        }
        return list
    }
}
