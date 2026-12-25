package com.example.callguard

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Main Default Dialer Screen:
 * - Default launch view: Clean Keypad and dialed number display pinned to the bottom.
 * - Debounced async contact lookup (never blocks main thread).
 * - Home Tab: Contact Search Bar, Horizontal Favourites, and Room-backed Call History.
 * - Protection / ROLE_DIALER status banner.
 * - Does NOT request RECORD_AUDIO during normal dialer setup.
 * - Masks phone numbers before logging and redacts diagnostics on export.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var dialerRole: DialerRoleManager

    // Default Dialer Gate vs Main Content
    private lateinit var layoutDefaultDialerGate: LinearLayout
    private lateinit var btnSetAsDefault: Button
    private lateinit var layoutMainContent: LinearLayout
    private var hasCompletedPostRoleSetup = false
    private var pendingDialIntent: Intent? = null

    // Top Bar & Banners
    private lateinit var btnMenu: ImageButton
    private lateinit var bannerProtectionStatus: LinearLayout
    private lateinit var tvProtectionStatusBanner: TextView
    private lateinit var tvProtectionStatusAction: TextView
    private lateinit var bannerActiveCall: LinearLayout
    private lateinit var tvActiveCallBanner: TextView

    // View Containers (Tabs)
    private lateinit var layoutKeypadView: View
    private lateinit var ivKeypadBgPhoto: ImageView
    private lateinit var viewKeypadPhotoScrim: View
    private lateinit var layoutHomeView: LinearLayout
    private lateinit var layoutContactsView: LinearLayout

    // Bottom Navigation
    private lateinit var tabHome: LinearLayout
    private lateinit var pillTabHome: LinearLayout
    private lateinit var ivTabHome: ImageView
    private lateinit var tvTabHome: TextView
    private lateinit var tabKeypad: LinearLayout
    private lateinit var pillTabKeypad: LinearLayout
    private lateinit var ivTabKeypad: ImageView
    private lateinit var tvTabKeypad: TextView
    private lateinit var tabContacts: LinearLayout
    private lateinit var pillTabContacts: LinearLayout
    private lateinit var ivTabContacts: ImageView
    private lateinit var tvTabContacts: TextView

    // Dialpad Views
    private lateinit var scrollT9Matches: HorizontalScrollView
    private lateinit var layoutT9Matches: LinearLayout
    private lateinit var tvDialpadContactName: TextView
    private lateinit var etDialpadNumber: EditText
    private lateinit var btnBackspace: ImageButton
    private lateinit var btnPlaceCall: ImageButton

    // Contacts Tab
    private lateinit var etFilterContacts: EditText
    private lateinit var btnNewContact: ImageButton
    private lateinit var tvEmptyContacts: TextView
    private lateinit var rvContacts: RecyclerView
    private lateinit var contactsAdapter: ContactsAdapter
    private var allContactsCache: List<ContactHelper.ContactItem> = emptyList()
    private var contactsLoadJob: Job? = null

    // Home Tab: Search, Favourites & Call History
    private lateinit var etSearchContacts: EditText
    private lateinit var btnClearSearch: ImageButton
    private lateinit var rvSearchResults: RecyclerView
    private lateinit var layoutDefaultHomeContent: LinearLayout

    private lateinit var rvFavorites: RecyclerView
    private lateinit var tvEmptyFavorites: TextView
    private lateinit var favoritesAdapter: FavoritesAdapter

    private lateinit var searchAdapter: ContactSearchAdapter

    private lateinit var layoutEmptyHistory: LinearLayout
    private lateinit var rvCallHistory: RecyclerView
    private lateinit var historyAdapter: CallHistoryAdapter
    private lateinit var btnFilterAll: Button
    private lateinit var btnFilterIncoming: Button
    private lateinit var btnFilterOutgoing: Button
    private lateinit var btnFilterMissed: Button
    private var currentHistoryFilter = HistoryFilter.ALL
    private var allHistoryRecords: List<CallRecord> = emptyList()

    private var previewLookupJob: Job? = null
    private var searchJob: Job? = null
    private var favoritesJob: Job? = null

    private val roleLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val held = dialerRole.isDialerRoleHeld()
            ActiveCallStore.updateDialerRoleHeld(held)
            CallStateLogger.log("ROLE", "Role request finished resultCode=${result.resultCode} held=$held")
            updateDefaultDialerGate()
            if (held) {
                Toast.makeText(this, "CallGuard is now your default phone app!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Please set CallGuard as default phone app to continue", Toast.LENGTH_SHORT).show()
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            CallStateLogger.log(
                "PERM",
                grants.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" },
            )
            if (grants[Manifest.permission.READ_CONTACTS] == true) {
                ContactHelper.clearCache()
                loadFavorites()
                loadAllContacts()
                historyAdapter.notifyDataSetChanged()
                updateContactNamePreview()
            }
            if (grants[Manifest.permission.READ_CALL_LOG] == true) {
                CallHistoryRepository.syncDeviceCallLog(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CallPolicyRepository.init(this)
        CallHistoryRepository.init(this)
        CallVibrator.init(this)

        setContentView(R.layout.activity_main)

        dialerRole = DialerRoleManager(this)

        bindViews()
        setupDefaultDialerGate()
        setupBottomNav()
        setupDialpad()
        setupHomeFeatures()
        setupMenu()
        setupActiveCallBanner()
        pendingDialIntent = intent

        val initialTab = when (AppPreferences.getLaunchScreen()) {
            LaunchScreen.HOME -> NavigationTab.HOME
            LaunchScreen.KEYPAD -> NavigationTab.KEYPAD
            LaunchScreen.CONTACTS -> NavigationTab.CONTACTS
        }
        showTab(initialTab)
        updateDefaultDialerGate()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ActiveCallStore.state.collect { renderCallState(it) }
                }
                launch {
                    CallPolicyRepository.policyFlow.collect {
                        updateProtectionBanner()
                    }
                }
                launch {
                    CallHistoryRepository.historyFlow.collect { records ->
                        allHistoryRecords = records
                        applyHistoryFilter()
                        if (records.isNotEmpty()) {
                            launch {
                                var updated = false
                                for (num in records.asSequence().map { it.phoneNumber }.distinct().take(50)) {
                                    if (ContactHelper.getCachedContact(num) == null) {
                                        val resolved = ContactHelper.getContactAsync(this@MainActivity, num)
                                        if (resolved != null) updated = true
                                    }
                                }
                                if (updated) applyHistoryFilter()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateDefaultDialerGate()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (dialerRole.isDialerRoleHeld()) {
            handleDialIntent(intent)
        } else {
            pendingDialIntent = intent
        }
    }

    private fun setupDefaultDialerGate() {
        btnSetAsDefault.setOnClickListener {
            handleDefaultPhoneMenu()
        }
    }

    /**
     * Strictly gates the entire app behind ROLE_DIALER:
     * Users only see the onboarding screen until CallGuard is the default phone app.
     */
    private fun updateDefaultDialerGate() {
        val held = dialerRole.isDialerRoleHeld()
        ActiveCallStore.updateDialerRoleHeld(held)
        if (held) {
            layoutDefaultDialerGate.visibility = View.GONE
            layoutMainContent.visibility = View.VISIBLE
            updateProtectionBanner()
            if (!hasCompletedPostRoleSetup) {
                hasCompletedPostRoleSetup = true
                requestRuntimePermissions()
                pendingDialIntent?.let {
                    handleDialIntent(it)
                    pendingDialIntent = null
                }
            }
            loadFavorites()
            loadAllContacts()
            CallHistoryRepository.syncDeviceCallLog(this)
            updateContactNamePreview()
        } else {
            hasCompletedPostRoleSetup = false
            layoutDefaultDialerGate.visibility = View.VISIBLE
            layoutMainContent.visibility = View.GONE
        }
    }

    private fun bindViews() {
        layoutDefaultDialerGate = findViewById(R.id.layoutDefaultDialerGate)
        btnSetAsDefault = findViewById(R.id.btnSetAsDefault)
        layoutMainContent = findViewById(R.id.layoutMainContent)

        btnMenu = findViewById(R.id.btnMenu)
        bannerProtectionStatus = findViewById(R.id.bannerProtectionStatus)
        tvProtectionStatusBanner = findViewById(R.id.tvProtectionStatusBanner)
        tvProtectionStatusAction = findViewById(R.id.tvProtectionStatusAction)
        bannerActiveCall = findViewById(R.id.bannerActiveCall)
        tvActiveCallBanner = findViewById(R.id.tvActiveCallBanner)

        layoutKeypadView = findViewById(R.id.layoutKeypadView)
        ivKeypadBgPhoto = findViewById(R.id.ivKeypadBgPhoto)
        viewKeypadPhotoScrim = findViewById(R.id.viewKeypadPhotoScrim)
        layoutHomeView = findViewById(R.id.layoutHomeView)
        layoutContactsView = findViewById(R.id.layoutContactsView)

        tabHome = findViewById(R.id.tabHome)
        pillTabHome = findViewById(R.id.pillTabHome)
        ivTabHome = findViewById(R.id.ivTabHome)
        tvTabHome = findViewById(R.id.tvTabHome)

        tabKeypad = findViewById(R.id.tabKeypad)
        pillTabKeypad = findViewById(R.id.pillTabKeypad)
        ivTabKeypad = findViewById(R.id.ivTabKeypad)
        tvTabKeypad = findViewById(R.id.tvTabKeypad)

        tabContacts = findViewById(R.id.tabContacts)
        pillTabContacts = findViewById(R.id.pillTabContacts)
        ivTabContacts = findViewById(R.id.ivTabContacts)
        tvTabContacts = findViewById(R.id.tvTabContacts)

        scrollT9Matches = findViewById(R.id.scrollT9Matches)
        layoutT9Matches = findViewById(R.id.layoutT9Matches)
        tvDialpadContactName = findViewById(R.id.tvDialpadContactName)
        etDialpadNumber = findViewById(R.id.etDialpadNumber)
        btnBackspace = findViewById(R.id.btnBackspace)
        btnPlaceCall = findViewById(R.id.btnPlaceCall)

        etFilterContacts = findViewById(R.id.etFilterContacts)
        btnNewContact = findViewById(R.id.btnNewContact)
        tvEmptyContacts = findViewById(R.id.tvEmptyContacts)
        rvContacts = findViewById(R.id.rvContacts)

        etSearchContacts = findViewById(R.id.etSearchContacts)
        btnClearSearch = findViewById(R.id.btnClearSearch)
        rvSearchResults = findViewById(R.id.rvSearchResults)
        layoutDefaultHomeContent = findViewById(R.id.layoutDefaultHomeContent)

        rvFavorites = findViewById(R.id.rvFavorites)
        tvEmptyFavorites = findViewById(R.id.tvEmptyFavorites)

        layoutEmptyHistory = findViewById(R.id.layoutEmptyHistory)
        rvCallHistory = findViewById(R.id.rvCallHistory)
        btnFilterAll = findViewById(R.id.btnFilterAll)
        btnFilterIncoming = findViewById(R.id.btnFilterIncoming)
        btnFilterOutgoing = findViewById(R.id.btnFilterOutgoing)
        btnFilterMissed = findViewById(R.id.btnFilterMissed)
    }

    private fun updateProtectionBanner() {
        val held = dialerRole.isDialerRoleHeld()
        val policy = CallPolicyRepository.getPolicy()
        when {
            !held -> {
                bannerProtectionStatus.visibility = View.VISIBLE
                tvProtectionStatusBanner.text = "Protection inactive — not default phone app"
                tvProtectionStatusAction.text = "Restore"
                bannerProtectionStatus.setOnClickListener { handleDefaultPhoneMenu() }
            }
            !policy.protectionEnabled -> {
                bannerProtectionStatus.visibility = View.VISIBLE
                tvProtectionStatusBanner.text = "CallGuard protection is turned OFF"
                tvProtectionStatusAction.text = "Settings"
                bannerProtectionStatus.setOnClickListener {
                    startActivity(Intent(this, SettingsActivity::class.java))
                }
            }
            else -> {
                bannerProtectionStatus.visibility = View.GONE
            }
        }
    }

    private enum class NavigationTab {
        HOME, KEYPAD, CONTACTS
    }

    private fun setupBottomNav() {
        tabHome.setOnClickListener { showTab(NavigationTab.HOME) }
        tabKeypad.setOnClickListener { showTab(NavigationTab.KEYPAD) }
        tabContacts.setOnClickListener { showTab(NavigationTab.CONTACTS) }
    }

    private fun showTab(tab: NavigationTab) {
        val activeColor = ContextCompat.getColor(this, R.color.cg_primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.cg_text_secondary)

        layoutHomeView.visibility = if (tab == NavigationTab.HOME) View.VISIBLE else View.GONE
        layoutKeypadView.visibility = if (tab == NavigationTab.KEYPAD) View.VISIBLE else View.GONE
        layoutContactsView.visibility = if (tab == NavigationTab.CONTACTS) View.VISIBLE else View.GONE

        pillTabHome.background = if (tab == NavigationTab.HOME) ContextCompat.getDrawable(this, R.drawable.bg_nav_pill) else null
        ivTabHome.setColorFilter(if (tab == NavigationTab.HOME) activeColor else inactiveColor)
        tvTabHome.setTextColor(if (tab == NavigationTab.HOME) activeColor else inactiveColor)

        pillTabKeypad.background = if (tab == NavigationTab.KEYPAD) ContextCompat.getDrawable(this, R.drawable.bg_nav_pill) else null
        ivTabKeypad.setColorFilter(if (tab == NavigationTab.KEYPAD) activeColor else inactiveColor)
        tvTabKeypad.setTextColor(if (tab == NavigationTab.KEYPAD) activeColor else inactiveColor)

        pillTabContacts.background = if (tab == NavigationTab.CONTACTS) ContextCompat.getDrawable(this, R.drawable.bg_nav_pill) else null
        ivTabContacts.setColorFilter(if (tab == NavigationTab.CONTACTS) activeColor else inactiveColor)
        tvTabContacts.setTextColor(if (tab == NavigationTab.CONTACTS) activeColor else inactiveColor)

        if (tab == NavigationTab.HOME) loadFavorites()
        if (tab == NavigationTab.CONTACTS) loadAllContacts()
    }

    private fun setupHomeFeatures() {
        favoritesAdapter = FavoritesAdapter { phoneNumber -> openQuickCall(phoneNumber) }
        rvFavorites.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvFavorites.adapter = favoritesAdapter

        searchAdapter = ContactSearchAdapter { phoneNumber -> openQuickCall(phoneNumber) }
        rvSearchResults.layoutManager = LinearLayoutManager(this)
        rvSearchResults.adapter = searchAdapter

        etSearchContacts.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                searchJob?.cancel()
                if (query.isNotEmpty()) {
                    btnClearSearch.visibility = View.VISIBLE
                    rvSearchResults.visibility = View.VISIBLE
                    layoutDefaultHomeContent.visibility = View.GONE
                    searchJob = lifecycleScope.launch {
                        delay(150L)
                        val results = ContactHelper.searchContactsAsync(this@MainActivity, query)
                        searchAdapter.submitList(results)
                    }
                } else {
                    btnClearSearch.visibility = View.GONE
                    searchAdapter.submitList(emptyList())
                    rvSearchResults.visibility = View.GONE
                    layoutDefaultHomeContent.visibility = View.VISIBLE
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnClearSearch.setOnClickListener { etSearchContacts.setText("") }

        historyAdapter = CallHistoryAdapter(
            onCallClick = { phoneNumber -> openQuickCall(phoneNumber) },
            onAvatarClick = { record -> openCallerDetailsFromCall(record) },
            onHistoryClick = { record -> openCallerHistoryForRecord(record) },
            onMessageClick = { phoneNumber -> CallActionHelpers.openSms(this, phoneNumber) },
            onRecordLongPress = { record ->
                CallActionHelpers.showLongPressMenu(
                    context = this,
                    record = record,
                    onCallClick = { num -> openQuickCall(num) },
                    onOpenDetails = { rec -> openCallerDetailsFromCall(rec) },
                    onOpenHistory = { rec -> openCallerHistoryForRecord(rec) },
                )
            },
        )
        rvCallHistory.layoutManager = LinearLayoutManager(this)
        rvCallHistory.adapter = historyAdapter

        btnFilterAll.setOnClickListener { setHistoryFilter(HistoryFilter.ALL) }
        btnFilterIncoming.setOnClickListener { setHistoryFilter(HistoryFilter.INCOMING) }
        btnFilterOutgoing.setOnClickListener { setHistoryFilter(HistoryFilter.OUTGOING) }
        btnFilterMissed.setOnClickListener { setHistoryFilter(HistoryFilter.MISSED) }

        // Contacts Tab setup -> opens unified CallerDetailActivity
        contactsAdapter = ContactsAdapter(
            onContactOpen = { item ->
                val intent = Intent(this, CallerDetailActivity::class.java).apply {
                    item.lookupKey?.let { putExtra(CallerDetailActivity.EXTRA_CONTACT_LOOKUP_KEY, it) }
                    putExtra(CallerDetailActivity.EXTRA_CONTACT_ID, item.id)
                    putExtra(CallerDetailActivity.EXTRA_PHONE_NUMBER, item.phoneNumber)
                }
                startActivity(intent)
            },
            onCallClick = { item ->
                val numberOpts = if (item.allNumbers.isNotEmpty()) {
                    item.allNumbers.map { QuickCallSheet.NumberOption(it.number, it.typeLabel()) }
                } else {
                    listOf(QuickCallSheet.NumberOption(item.phoneNumber))
                }
                QuickCallSheet.showMulti(
                    context = this,
                    numbers = numberOpts,
                    displayName = item.name,
                    photoUri = item.photoUri,
                    onPermissionNeeded = { requestRuntimePermissions() },
                )
            },
        )
        rvContacts.layoutManager = LinearLayoutManager(this)
        rvContacts.adapter = contactsAdapter

        btnNewContact.setOnClickListener {
            startActivity(Intent(this, ContactEditorActivity::class.java))
        }

        etFilterContacts.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyContactsFilter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        loadFavorites()
        loadAllContacts()
    }

    private fun loadAllContacts() {
        contactsLoadJob?.cancel()
        contactsLoadJob = lifecycleScope.launch {
            allContactsCache = ContactHelper.getAllContactsAsync(this@MainActivity)
            applyContactsFilter(etFilterContacts.text?.toString().orEmpty())
            updateT9Matches(etDialpadNumber.text?.toString().orEmpty())
        }
    }

    private fun applyContactsFilter(query: String) {
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) {
            allContactsCache
        } else {
            allContactsCache.filter {
                it.name.lowercase().contains(q) ||
                    it.allNumbers.any { n -> n.number.lowercase().contains(q) } ||
                    it.phoneNumber.lowercase().contains(q)
            }
        }
        contactsAdapter.submitList(filtered)
        tvEmptyContacts.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        rvContacts.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun updateT9Matches(rawInput: String) {
        val matches = T9Matcher.filterContacts(rawInput, allContactsCache, limit = 6)
        layoutT9Matches.removeAllViews()
        if (matches.isEmpty()) {
            scrollT9Matches.visibility = View.GONE
            return
        }
        scrollT9Matches.visibility = View.VISIBLE
        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (7 * resources.displayMetrics.density).toInt()
        val marginE = (8 * resources.displayMetrics.density).toInt()

        for (item in matches) {
            val chip = TextView(this).apply {
                text = "${item.name} • ${PiiMasker.maskPhoneNumber(item.phoneNumber)}"
                setBackgroundResource(R.drawable.bg_chip)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.cg_primary))
                textSize = 12f
                setPadding(padH, padV, padH, padV)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = marginE }
                setOnClickListener {
                    val numberOpts = if (item.allNumbers.isNotEmpty()) {
                        item.allNumbers.map { QuickCallSheet.NumberOption(it.number, it.typeLabel()) }
                    } else {
                        listOf(QuickCallSheet.NumberOption(item.phoneNumber))
                    }
                    QuickCallSheet.showMulti(
                        context = this@MainActivity,
                        numbers = numberOpts,
                        displayName = item.name,
                        photoUri = item.photoUri,
                        onPermissionNeeded = { requestRuntimePermissions() },
                    )
                }
            }
            layoutT9Matches.addView(chip)
        }
    }

    private fun openCallerDetailsFromCall(record: CallRecord) {
        val intent = Intent(this, CallerDetailActivity::class.java).apply {
            putExtra(CallerDetailActivity.EXTRA_PHONE_NUMBER, record.phoneNumber)
            putExtra(CallerDetailActivity.EXTRA_CALL_ID, record.callId)
        }
        startActivity(intent)
    }

    private fun openCallerHistoryForRecord(record: CallRecord) {
        val contactName = ContactHelper.getCachedContact(record.phoneNumber)?.name
        val intent = Intent(this, CallerHistoryActivity::class.java).apply {
            putExtra(CallerHistoryActivity.EXTRA_PHONE_NUMBER, record.phoneNumber)
            contactName?.let { putExtra(CallerHistoryActivity.EXTRA_DISPLAY_NAME, it) }
        }
        startActivity(intent)
    }

    private fun setHistoryFilter(filter: HistoryFilter) {
        currentHistoryFilter = filter
        updateFilterChip(btnFilterAll, filter == HistoryFilter.ALL)
        updateFilterChip(btnFilterIncoming, filter == HistoryFilter.INCOMING)
        updateFilterChip(btnFilterOutgoing, filter == HistoryFilter.OUTGOING)
        updateFilterChip(btnFilterMissed, filter == HistoryFilter.MISSED)
        applyHistoryFilter()
    }

    private fun updateFilterChip(btn: Button, active: Boolean) {
        btn.setBackgroundResource(if (active) R.drawable.bg_button_primary else R.drawable.bg_preset_chip)
        btn.setTextColor(
            ContextCompat.getColor(
                this,
                if (active) R.color.cg_on_primary else R.color.cg_text_primary,
            ),
        )
    }

    private fun applyHistoryFilter() {
        val filtered = CallHistoryGrouper.filterRecords(
            records = allHistoryRecords,
            filter = currentHistoryFilter,
            query = etSearchContacts.text?.toString().orEmpty(),
            contactNameResolver = { num -> ContactHelper.getCachedContact(num)?.name },
        )
        historyAdapter.submitList(filtered)
        val isEmpty = filtered.isEmpty()
        layoutEmptyHistory.visibility = if (isEmpty) View.VISIBLE else View.GONE
        rvCallHistory.visibility = if (isEmpty) View.GONE else View.VISIBLE
    }

    private fun loadFavorites() {
        favoritesJob?.cancel()
        favoritesJob = lifecycleScope.launch {
            val favorites = ContactHelper.getStarredContactsAsync(this@MainActivity)
            favoritesAdapter.submitList(favorites)
            tvEmptyFavorites.visibility = if (favorites.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    /** Opens the compact Quick Call Window directly without redirecting to the Keypad tab. */
    private fun openQuickCall(phoneNumber: String) {
        QuickCallSheet.show(
            context = this,
            phoneNumber = phoneNumber,
            onPermissionNeeded = { requestRuntimePermissions() },
        )
    }

    private fun setupDialpad() {
        fun appendDigit(d: String) {
            val current = etDialpadNumber.text.toString()
            etDialpadNumber.setText(current + d)
            etDialpadNumber.setSelection(etDialpadNumber.text.length)
        }

        etDialpadNumber.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateContactNamePreview()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        findViewById<Button>(R.id.btnDigit1).setOnClickListener { appendDigit("1") }
        findViewById<Button>(R.id.btnDigit2).setOnClickListener { appendDigit("2") }
        findViewById<Button>(R.id.btnDigit3).setOnClickListener { appendDigit("3") }
        findViewById<Button>(R.id.btnDigit4).setOnClickListener { appendDigit("4") }
        findViewById<Button>(R.id.btnDigit5).setOnClickListener { appendDigit("5") }
        findViewById<Button>(R.id.btnDigit6).setOnClickListener { appendDigit("6") }
        findViewById<Button>(R.id.btnDigit7).setOnClickListener { appendDigit("7") }
        findViewById<Button>(R.id.btnDigit8).setOnClickListener { appendDigit("8") }
        findViewById<Button>(R.id.btnDigit9).setOnClickListener { appendDigit("9") }
        findViewById<Button>(R.id.btnDigitStar).setOnClickListener { appendDigit("*") }
        findViewById<Button>(R.id.btnDigitHash).setOnClickListener { appendDigit("#") }

        val btn0 = findViewById<Button>(R.id.btnDigit0)
        btn0.setOnClickListener { appendDigit("0") }
        btn0.setOnLongClickListener {
            appendDigit("+")
            true
        }

        btnBackspace.setOnClickListener {
            val text = etDialpadNumber.text.toString()
            if (text.isNotEmpty()) {
                etDialpadNumber.setText(text.substring(0, text.length - 1))
                etDialpadNumber.setSelection(etDialpadNumber.text.length)
            }
        }
        btnBackspace.setOnLongClickListener {
            etDialpadNumber.setText("")
            true
        }

        btnPlaceCall.setOnClickListener { placeCall() }
    }

    private fun updateContactNamePreview() {
        val num = etDialpadNumber.text.toString().trim()
        btnBackspace.visibility = if (num.isNotEmpty()) View.VISIBLE else View.INVISIBLE
        previewLookupJob?.cancel()

        if (num.isEmpty()) {
            applyPreviewContact(null)
            updateT9Matches("")
            return
        }

        // Update live T9 contact matches directly above the Keypad.
        updateT9Matches(num)

        // Fast cache hit on main thread; otherwise fetch asynchronously off main thread.
        val cached = ContactHelper.getCachedContact(num)
        applyPreviewContact(cached)

        previewLookupJob = lifecycleScope.launch {
            delay(100L)
            val resolved = ContactHelper.getContactAsync(this@MainActivity, num)
            if (etDialpadNumber.text.toString().trim() == num) {
                applyPreviewContact(resolved)
            }
        }
    }

    private fun applyPreviewContact(contact: ContactHelper.ContactDetails?) {
        if (contact != null) {
            tvDialpadContactName.text = contact.name
            tvDialpadContactName.visibility = View.VISIBLE
            if (!contact.photoUri.isNullOrBlank()) {
                try {
                    ivKeypadBgPhoto.setImageURI(Uri.parse(contact.photoUri))
                    ivKeypadBgPhoto.visibility = View.VISIBLE
                    viewKeypadPhotoScrim.visibility = View.VISIBLE
                } catch (_: Exception) {
                    ivKeypadBgPhoto.visibility = View.GONE
                    viewKeypadPhotoScrim.visibility = View.GONE
                }
            } else {
                ivKeypadBgPhoto.visibility = View.GONE
                viewKeypadPhotoScrim.visibility = View.GONE
            }
        } else {
            tvDialpadContactName.visibility = View.GONE
            ivKeypadBgPhoto.visibility = View.GONE
            viewKeypadPhotoScrim.visibility = View.GONE
        }
    }

    private fun handleDialIntent(intent: Intent?) {
        val i = intent ?: return
        if (i.action == Intent.ACTION_DIAL || i.action == Intent.ACTION_VIEW) {
            val number = i.data?.schemeSpecificPart
            if (!number.isNullOrBlank()) {
                etDialpadNumber.setText(number)
                etDialpadNumber.setSelection(number.length)
                showTab(NavigationTab.KEYPAD)
                updateContactNamePreview()
                CallStateLogger.log("DIAL", "ACTION_DIAL received (${PiiMasker.maskPhoneNumber(number)})")
            }
        }
    }

    private fun placeCall() {
        val number = etDialpadNumber.text.toString().trim()
        if (number.isEmpty()) {
            Toast.makeText(this, "Please dial a phone number first", Toast.LENGTH_SHORT).show()
            return
        }
        if (CallPlacementController.isEmergencyNumber(number)) {
            CallPlacementController.placeCall(this, number)
            return
        }
        val accounts = CallPlacementController.getAvailableAccounts(this)
        val resolvedHandle = SimPreferenceRepository.resolveHandleForCall(
            phoneNumber = number,
            manualHandle = null,
            deviceDefaultHandle = CallPlacementController.getDeviceDefaultAccount(this),
            availableAccounts = accounts,
        )
        if (accounts.size >= 2 && resolvedHandle == null) {
            QuickCallSheet.show(
                context = this,
                phoneNumber = number,
                onPermissionNeeded = { requestRuntimePermissions() },
            )
            return
        }
        when (val result = CallPlacementController.placeCall(this, number, resolvedHandle)) {
            is PlacementResult.HandedOffToTelecom -> Unit
            is PlacementResult.Debounced -> Unit
            is PlacementResult.MissingCallPermission -> {
                requestRuntimePermissions()
                Toast.makeText(this, "Grant Phone permission to place calls", Toast.LENGTH_LONG).show()
            }
            is PlacementResult.RoleNotHeld -> {
                updateDefaultDialerGate()
            }
            is PlacementResult.SimUnavailable -> {
                Toast.makeText(this, result.message, Toast.LENGTH_SHORT).show()
            }
            is PlacementResult.InvalidNumber -> {
                Toast.makeText(this, "Please dial a valid phone number", Toast.LENGTH_SHORT).show()
            }
            is PlacementResult.Failed -> {
                Toast.makeText(this, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun setupActiveCallBanner() {
        bannerActiveCall.setOnClickListener {
            val intent = Intent(this, CallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }
    }

    private fun renderCallState(state: StoreState) {
        val primary = state.primary
        if (primary != null) {
            bannerActiveCall.visibility = View.VISIBLE
            val displayLabel = ContactHelper.getCachedContact(primary.phoneNumber)?.name
                ?: primary.phoneNumber
                ?: "Cellular Call"

            val status = when {
                state.roleLost -> "Protection inactive"
                primary.session.state == SessionState.WAITING_FOR_CONFIRMATION -> "LIMIT REACHED - Confirm"
                primary.session.state == SessionState.SNOOZED -> "Snoozed"
                primary.session.state == SessionState.HOLDING -> "On hold"
                else -> CallStateNames.state(primary.state)
            }
            tvActiveCallBanner.text = "$displayLabel • $status (Tap to open)"
        } else {
            bannerActiveCall.visibility = View.GONE
        }
    }

    // ---- Overflow Menu (⋮) ----------------------------------------------------------------

    private fun setupMenu() {
        btnMenu.setOnClickListener { view ->
            val popup = PopupMenu(this, view)
            popup.menuInflater.inflate(R.menu.menu_main, popup.menu)
            popup.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.menu_settings -> {
                        startActivity(Intent(this, SettingsActivity::class.java))
                        true
                    }
                    R.id.menu_default_phone -> {
                        handleDefaultPhoneMenu()
                        true
                    }
                    R.id.menu_diagnostics -> {
                        showDiagnosticsDialog()
                        true
                    }
                    R.id.menu_clear_history -> {
                        showClearHistoryDialog()
                        true
                    }
                    else -> false
                }
            }
            popup.show()
        }
    }

    private fun handleDefaultPhoneMenu() {
        if (dialerRole.isDialerRoleHeld()) {
            Toast.makeText(this, "CallGuard is already the default phone app!", Toast.LENGTH_SHORT).show()
        } else {
            val intent = dialerRole.createRequestIntent()
            if (intent != null) {
                roleLauncher.launch(intent)
            } else {
                Toast.makeText(this, "ROLE_DIALER not available on this device", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showDiagnosticsDialog() {
        val held = dialerRole.isDialerRoleHeld()
        val policy = CallPolicyRepository.getPolicy()
        val fsiStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val granted = getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
            if (granted) "GRANTED" else "DENIED"
        } else {
            "N/A (API < 34)"
        }

        val presenceChStatus = getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(POCInCallService.CHANNEL_PRESENCE)
            ?.let { if (it.importance >= NotificationManager.IMPORTANCE_HIGH) "ENABLED" else "LOW/MUTED" }
            ?: "NOT CREATED"

        val rawReport = buildString {
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
            appendLine("ROLE_DIALER: ${if (held) "HELD (OK)" else "NOT HELD"}")
            appendLine("Presence Channel: $presenceChStatus")
            appendLine("Full-Screen Alerts: $fsiStatus")
            appendLine("Global Protection: ${if (policy.protectionEnabled) "ON" else "OFF"}")
            appendLine("SIM Default Mode: ${SimPreferenceRepository.getDefaultMode()}")
            appendLine("Auto-End Enabled Numbers: ${AutoEndContactRepository.enabledNumbersFlow.value.size}")
            appendLine("Policy: Limit=${policy.maxDurationSeconds}s | Snooze=${policy.snoozeDurationSeconds}s | Window=${policy.confirmationWindowSeconds}s | Vibrate=${policy.vibrationEnabled}")
            appendLine("--- Recent Logs ---")
            append(CallStateLogger.lines.value.takeLast(25).joinToString("\n"))
        }
        val report = PiiMasker.redactNumbers(rawReport)

        AlertDialog.Builder(this)
            .setTitle("Diagnostics & Logs")
            .setMessage(report)
            .setPositiveButton("Copy") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("CallGuard Diagnostics", report))
                Toast.makeText(this, "Diagnostics copied to clipboard", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, report)
                startActivity(Intent.createChooser(send, "Share Diagnostics"))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showClearHistoryDialog() {
        AlertDialog.Builder(this)
            .setTitle("Clear Call History")
            .setMessage("Are you sure you want to delete all call history records?")
            .setPositiveButton("Clear") { _, _ ->
                CallHistoryRepository.clear()
                Toast.makeText(this, "Call history cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestRuntimePermissions() {
        // Privacy & separation: do NOT request RECORD_AUDIO during normal dialer setup.
        val perms = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CONTACTS,
        )
        if (dialerRole.isDialerRoleHeld()) {
            perms.add(Manifest.permission.READ_CALL_LOG)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val needed = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }
}
