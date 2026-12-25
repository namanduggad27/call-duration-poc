package com.example.callguard

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Dedicated screen showing ONLY the call history for one specific caller/number
 * (or all numbers belonging to a saved contact, with optional per-number filter chips).
 */
class CallerHistoryActivity : AppCompatActivity() {

    private lateinit var tvTitle: TextView
    private lateinit var tvSubtitle: TextView
    private lateinit var btnCall: ImageButton
    private lateinit var btnDetails: ImageButton
    private lateinit var scrollNumberFilter: HorizontalScrollView
    private lateinit var layoutNumberFilterChips: LinearLayout
    private lateinit var btnFilterAll: Button
    private lateinit var btnFilterIncoming: Button
    private lateinit var btnFilterOutgoing: Button
    private lateinit var btnFilterMissed: Button
    private lateinit var tvEmpty: TextView
    private lateinit var rvHistory: RecyclerView

    private lateinit var adapter: EntryAdapter
    private var targetNumbers: List<String> = emptyList()
    private var selectedNumberScope: String? = null // null = all targetNumbers
    private var lookupKey: String? = null
    private var displayName: String? = null
    private var currentFilter = HistoryFilter.ALL
    private var allRecords: List<CallRecord> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CallHistoryRepository.init(this)
        setContentView(R.layout.activity_caller_history)

        val singleNum = intent.getStringExtra(EXTRA_PHONE_NUMBER)
        val multiNums = intent.getStringArrayListExtra(EXTRA_PHONE_NUMBERS)
        lookupKey = intent.getStringExtra(EXTRA_CONTACT_LOOKUP_KEY)
        displayName = intent.getStringExtra(EXTRA_DISPLAY_NAME)

        targetNumbers = when {
            !multiNums.isNullOrEmpty() -> multiNums.distinct()
            !singleNum.isNullOrBlank() -> listOf(singleNum)
            else -> emptyList()
        }

        findViewById<ImageButton>(R.id.btnCallerHistBack).setOnClickListener { finish() }
        tvTitle = findViewById(R.id.tvCallerHistTitle)
        tvSubtitle = findViewById(R.id.tvCallerHistSubtitle)
        btnCall = findViewById(R.id.btnCallerHistCall)
        btnDetails = findViewById(R.id.btnCallerHistDetails)
        scrollNumberFilter = findViewById(R.id.scrollNumberFilter)
        layoutNumberFilterChips = findViewById(R.id.layoutNumberFilterChips)
        btnFilterAll = findViewById(R.id.btnChFilterAll)
        btnFilterIncoming = findViewById(R.id.btnChFilterIncoming)
        btnFilterOutgoing = findViewById(R.id.btnChFilterOutgoing)
        btnFilterMissed = findViewById(R.id.btnChFilterMissed)
        tvEmpty = findViewById(R.id.tvCallerHistEmpty)
        rvHistory = findViewById(R.id.rvCallerHistory)

        val fallbackTitle = displayName
            ?: targetNumbers.firstOrNull()?.let { ContactHelper.getCachedContact(it)?.name ?: it }
            ?: "Caller history"
        tvTitle.text = fallbackTitle

        val callTarget = targetNumbers.firstOrNull()
        val isDialable = callTarget != null && !PhoneNumberNormalizer.isPrivateOrUnavailable(callTarget)
        btnCall.visibility = if (isDialable) View.VISIBLE else View.GONE
        btnCall.setOnClickListener {
            if (targetNumbers.size > 1) {
                QuickCallSheet.showMulti(
                    context = this,
                    numbers = targetNumbers.map { QuickCallSheet.NumberOption(it) },
                    displayName = displayName,
                )
            } else if (callTarget != null) {
                QuickCallSheet.show(this, callTarget, displayName = displayName)
            }
        }

        btnDetails.setOnClickListener {
            openCallerDetails(callId = null, number = callTarget)
        }

        btnFilterAll.setOnClickListener { setFilter(HistoryFilter.ALL) }
        btnFilterIncoming.setOnClickListener { setFilter(HistoryFilter.INCOMING) }
        btnFilterOutgoing.setOnClickListener { setFilter(HistoryFilter.OUTGOING) }
        btnFilterMissed.setOnClickListener { setFilter(HistoryFilter.MISSED) }

        adapter = EntryAdapter(
            onOpenDetails = { rec -> openCallerDetails(rec.callId, rec.phoneNumber) },
            onDelete = { rec -> CallActionHelpers.confirmDeleteLocalRecord(this, rec) },
        )
        rvHistory.layoutManager = LinearLayoutManager(this)
        rvHistory.adapter = adapter

        if (targetNumbers.size > 1) {
            renderNumberScopeChips()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                CallHistoryRepository.historyFlow.collect { records ->
                    allRecords = records
                    renderList()
                }
            }
        }
    }

    private fun openCallerDetails(callId: String?, number: String?) {
        val intent = Intent(this, CallerDetailActivity::class.java).apply {
            if (!lookupKey.isNullOrBlank()) putExtra(CallerDetailActivity.EXTRA_CONTACT_LOOKUP_KEY, lookupKey)
            if (!number.isNullOrBlank()) putExtra(CallerDetailActivity.EXTRA_PHONE_NUMBER, number)
            if (!callId.isNullOrBlank()) putExtra(CallerDetailActivity.EXTRA_CALL_ID, callId)
        }
        startActivity(intent)
    }

    private fun renderNumberScopeChips() {
        scrollNumberFilter.visibility = View.VISIBLE
        layoutNumberFilterChips.removeAllViews()
        val marginE = (6 * resources.displayMetrics.density).toInt()
        val padH = (12 * resources.displayMetrics.density).toInt()

        fun makeChip(label: String, scope: String?): Button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            stateListAnimator = null
            setPadding(padH, 0, padH, 0)
            val active = selectedNumberScope == scope
            setBackgroundResource(if (active) R.drawable.bg_button_primary else R.drawable.bg_preset_chip)
            setTextColor(
                ContextCompat.getColor(
                    this@CallerHistoryActivity,
                    if (active) R.color.cg_on_primary else R.color.cg_text_primary,
                ),
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (34 * resources.displayMetrics.density).toInt(),
            ).apply { marginEnd = marginE }
            setOnClickListener {
                selectedNumberScope = scope
                renderNumberScopeChips()
                renderList()
            }
        }

        layoutNumberFilterChips.addView(makeChip("All numbers", null))
        for (n in targetNumbers) {
            layoutNumberFilterChips.addView(makeChip(n, n))
        }
    }

    private fun setFilter(filter: HistoryFilter) {
        currentFilter = filter
        fun style(btn: Button, active: Boolean) {
            btn.setBackgroundResource(if (active) R.drawable.bg_button_primary else R.drawable.bg_preset_chip)
            btn.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (active) R.color.cg_on_primary else R.color.cg_text_primary,
                ),
            )
        }
        style(btnFilterAll, filter == HistoryFilter.ALL)
        style(btnFilterIncoming, filter == HistoryFilter.INCOMING)
        style(btnFilterOutgoing, filter == HistoryFilter.OUTGOING)
        style(btnFilterMissed, filter == HistoryFilter.MISSED)
        renderList()
    }

    private fun renderList() {
        val activeNumbers = selectedNumberScope?.let { listOf(it) } ?: targetNumbers
        val callerRecords = CallHistoryRepository.filterRecordsForNumbers(allRecords, activeNumbers)
        val filtered = CallHistoryGrouper.filterRecords(callerRecords, currentFilter)

        tvSubtitle.text = if (filtered.size == 1) "1 call" else "${filtered.size} calls"
        adapter.submitList(filtered)
        tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        rvHistory.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
    }

    private class EntryAdapter(
        private val onOpenDetails: (CallRecord) -> Unit,
        private val onDelete: (CallRecord) -> Unit,
    ) : RecyclerView.Adapter<EntryAdapter.VH>() {

        private var items: List<CallRecord> = emptyList()
        private val df = SimpleDateFormat("MMM dd, yyyy • hh:mm a", Locale.getDefault())

        fun submitList(list: List<CallRecord>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_caller_history_entry, parent, false)
            return VH(view)
        }

        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])
        override fun getItemCount(): Int = items.size

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            private val ivIcon: ImageView = view.findViewById(R.id.ivEntryIcon)
            private val tvType: TextView = view.findViewById(R.id.tvEntryType)
            private val tvAuto: TextView = view.findViewById(R.id.tvEntryAutoEnded)
            private val tvTime: TextView = view.findViewById(R.id.tvEntryTime)
            private val tvMeta: TextView = view.findViewById(R.id.tvEntryMeta)
            private val btnDelete: Button = view.findViewById(R.id.btnEntryDelete)

            fun bind(rec: CallRecord) {
                val ctx = itemView.context
                val isMissed = rec.callType == CallType.MISSED || rec.callType == CallType.REJECTED
                ivIcon.setImageResource(
                    when (rec.callType) {
                        CallType.INCOMING -> R.drawable.ic_call_incoming
                        CallType.OUTGOING -> R.drawable.ic_call_outgoing
                        CallType.MISSED, CallType.REJECTED -> R.drawable.ic_call_missed
                        CallType.UNKNOWN -> R.drawable.ic_call_incoming
                    },
                )
                tvType.text = when (rec.callType) {
                    CallType.INCOMING -> "Incoming"
                    CallType.OUTGOING -> "Outgoing"
                    CallType.MISSED -> "Missed"
                    CallType.REJECTED -> "Declined"
                    CallType.UNKNOWN -> "Call"
                }
                tvType.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (isMissed) R.color.cg_missed_call else R.color.cg_text_primary,
                    ),
                )
                tvAuto.visibility = if (rec.autoDisconnected) View.VISIBLE else View.GONE
                tvTime.text = df.format(Date(rec.startTimestamp))

                val dur = "%02d:%02d".format(rec.durationSeconds / 60, rec.durationSeconds % 60)
                val reason = CallActionHelpers.formatTerminationReason(rec.terminationReason)
                val sim = rec.simAccount?.let { " • $it" }.orEmpty()
                val snooze = if (rec.snoozeCount > 0) " • ${rec.snoozeCount} snooze(s)" else ""
                tvMeta.text = "$dur • $reason$sim$snooze"

                itemView.setOnClickListener { onOpenDetails(rec) }
                btnDelete.setOnClickListener { onDelete(rec) }
            }
        }
    }

    companion object {
        const val EXTRA_PHONE_NUMBER = "extra_phone_number"
        const val EXTRA_PHONE_NUMBERS = "extra_phone_numbers"
        const val EXTRA_CONTACT_LOOKUP_KEY = "extra_contact_lookup_key"
        const val EXTRA_DISPLAY_NAME = "extra_display_name"
    }
}
