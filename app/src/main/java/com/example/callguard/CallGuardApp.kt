package com.example.callguard

import android.app.Application
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract

/**
 * Process-level initializer so cold-start calls arriving directly in POCInCallService
 * always have policy, Room database, vibrator, and contact-change observer ready.
 */
class CallGuardApp : Application() {
    private var contactsObserver: ContentObserver? = null

    override fun onCreate() {
        super.onCreate()
        PhoneNumberNormalizer.init(this)
        AppPreferences.init(this)
        AppPreferences.applySavedTheme()
        CallPolicyRepository.init(this)
        AutoEndContactRepository.init(this)
        SimPreferenceRepository.init(this)
        CallHistoryRepository.init(this)
        CallVibrator.init(this)
        registerContactsObserver()
    }

    private fun registerContactsObserver() {
        try {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    ContactHelper.clearCache()
                }
            }
            contentResolver.registerContentObserver(
                ContactsContract.Contacts.CONTENT_URI,
                true,
                observer,
            )
            contactsObserver = observer
        } catch (e: Exception) {
            CallStateLogger.debug("CONTACTS", "Could not register Contacts observer: ${e.javaClass.simpleName}")
        }
    }

    override fun onTerminate() {
        contactsObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (_: Exception) {}
        }
        contactsObserver = null
        super.onTerminate()
    }
}
