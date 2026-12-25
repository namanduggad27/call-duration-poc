package com.example.callguard

import android.content.Context
import com.example.callguard.db.AutoEndContactDao
import com.example.callguard.db.AutoEndContactEntity
import com.example.callguard.db.CallGuardDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class AutoEndContact(
    val normalizedNumber: String,
    val displayNumber: String,
    val contactLookupKey: String?,
    val addedAt: Long,
)

/**
 * Single source of truth for the opt-in Automatic Call Ending List.
 * Backed by Room (`auto_end_contacts`) and exposed via reactive StateFlows
 * so Settings, AutoEndContactsActivity, CallerDetailActivity, and ActiveCallStore
 * remain instantaneously synchronized.
 */
object AutoEndContactRepository {

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var dao: AutoEndContactDao? = null

    @Volatile
    private var observing = false

    private val _contactsFlow = MutableStateFlow<List<AutoEndContact>>(emptyList())
    val contactsFlow: StateFlow<List<AutoEndContact>> = _contactsFlow.asStateFlow()

    private val _enabledNumbersFlow = MutableStateFlow<Set<String>>(emptySet())
    val enabledNumbersFlow: StateFlow<Set<String>> = _enabledNumbersFlow.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        val appContext = context.applicationContext
        if (dao == null) {
            dao = CallGuardDatabase.getInstance(appContext).autoEndContactDao()
        }
        if (!observing) {
            observing = true
            val currentDao = dao ?: return
            repoScope.launch {
                currentDao.observeAll().collect { rows ->
                    val domain = rows.map {
                        AutoEndContact(
                            normalizedNumber = it.normalizedNumber,
                            displayNumber = it.displayNumber,
                            contactLookupKey = it.contactLookupKey,
                            addedAt = it.addedAt,
                        )
                    }
                    _contactsFlow.value = domain
                    _enabledNumbersFlow.value = domain.map { it.normalizedNumber }.toSet()
                }
            }
        }
    }

    fun observeEnabledNumbers(): StateFlow<Set<String>> = _enabledNumbersFlow

    fun observeEnabledContacts(): StateFlow<List<AutoEndContact>> = _contactsFlow

    fun isNumberEnabled(phoneNumber: String?): Boolean {
        val normalized = PhoneNumberNormalizer.normalize(phoneNumber) ?: return false
        return _enabledNumbersFlow.value.contains(normalized)
    }

    fun addNumber(phoneNumber: String, contactLookupKey: String? = null): Boolean {
        val normalized = PhoneNumberNormalizer.normalize(phoneNumber) ?: return false
        val entity = AutoEndContactEntity(
            normalizedNumber = normalized,
            displayNumber = phoneNumber.trim(),
            contactLookupKey = contactLookupKey,
            addedAt = System.currentTimeMillis(),
        )
        // Optimistic in-memory update for instantaneous two-way UI sync.
        val updatedSet = _enabledNumbersFlow.value + normalized
        _enabledNumbersFlow.value = updatedSet
        val updatedList = _contactsFlow.value.filterNot { it.normalizedNumber == normalized } +
            AutoEndContact(normalized, entity.displayNumber, contactLookupKey, entity.addedAt)
        _contactsFlow.value = updatedList.sortedByDescending { it.addedAt }

        val currentDao = dao ?: return true
        repoScope.launch {
            currentDao.upsert(entity)
        }
        return true
    }

    fun removeNumber(phoneNumber: String) {
        val normalized = PhoneNumberNormalizer.normalize(phoneNumber) ?: phoneNumber.trim()
        if (normalized.isEmpty()) return
        _enabledNumbersFlow.value = _enabledNumbersFlow.value - normalized
        _contactsFlow.value = _contactsFlow.value.filterNot { it.normalizedNumber == normalized }

        val currentDao = dao ?: return
        repoScope.launch {
            currentDao.deleteByNormalizedNumber(normalized)
        }
    }

    fun setNumberEnabled(phoneNumber: String, enabled: Boolean, contactLookupKey: String? = null): Boolean {
        return if (enabled) {
            addNumber(phoneNumber, contactLookupKey)
        } else {
            removeNumber(phoneNumber)
            true
        }
    }

    /** Test helper to populate enabled numbers without Android Room DB. */
    internal fun setEnabledForTest(numbers: Set<String>) {
        _enabledNumbersFlow.value = numbers
    }
}
