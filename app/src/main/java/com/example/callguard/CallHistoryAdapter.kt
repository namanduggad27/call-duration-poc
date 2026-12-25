package com.example.callguard

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Displays Room-backed call history with:
 * - Expandable consecutive grouping (preserves every individual record).
 * - Auto-disconnection indicator badge.
 * - Direct Quick Call tap on phone icon.
 * - Row tap to expand group or open CallDetailsDialog.
 * - Long-press context menu for copy, share, save contact, details, and local delete.
 */
class CallHistoryAdapter(
    private val onCallClick: (String) -> Unit,
    private val onRecordDetails: (CallRecord) -> Unit = {},
    private val onRecordLongPress: (CallRecord) -> Unit = {},
) : RecyclerView.Adapter<CallHistoryAdapter.ViewHolder>() {

    private sealed class DisplayItem {
        data class GroupHeader(val group: CallHistoryGroup, val expanded: Boolean) : DisplayItem()
        data class ChildRecord(val record: CallRecord) : DisplayItem()
    }

    private var groups: List<CallHistoryGroup> = emptyList()
    private val expandedKeys = HashSet<String>()
    private var displayItems: List<DisplayItem> = emptyList()

    private val dateFormat = SimpleDateFormat("MMM dd, hh:mm a", Locale.getDefault())

    fun submitList(newRecords: List<CallRecord>) {
        groups = CallHistoryGrouper.groupConsecutive(newRecords)
        rebuildDisplayItems()
    }

    private fun rebuildDisplayItems() {
        val list = mutableListOf<DisplayItem>()
        for (g in groups) {
            val isExpanded = g.isGroup && expandedKeys.contains(g.groupKey)
            list.add(DisplayItem.GroupHeader(g, isExpanded))
            if (isExpanded) {
                for (child in g.records) {
                    list.add(DisplayItem.ChildRecord(child))
                }
            }
        }
        displayItems = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_call_history, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        when (val item = displayItems[position]) {
            is DisplayItem.GroupHeader -> holder.bindHeader(item.group, item.expanded)
            is DisplayItem.ChildRecord -> holder.bindRecord(item.record, isChild = true, groupCount = 1, expanded = false, onToggle = null)
        }
    }

    override fun getItemCount(): Int = displayItems.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivDirection: ImageView = itemView.findViewById(R.id.ivDirection)
        private val tvContactName: TextView = itemView.findViewById(R.id.tvContactName)
        private val tvGroupCount: TextView = itemView.findViewById(R.id.tvGroupCount)
        private val tvPhoneNumber: TextView = itemView.findViewById(R.id.tvPhoneNumber)
        private val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)
        private val tvAutoEndedBadge: TextView = itemView.findViewById(R.id.tvAutoEndedBadge)
        private val tvDuration: TextView = itemView.findViewById(R.id.tvDuration)
        private val btnCallBack: ImageButton = itemView.findViewById(R.id.btnCallBack)

        fun bindHeader(group: CallHistoryGroup, expanded: Boolean) {
            val toggle: (() -> Unit)? = if (group.isGroup) {
                {
                    if (!expandedKeys.add(group.groupKey)) {
                        expandedKeys.remove(group.groupKey)
                    }
                    rebuildDisplayItems()
                }
            } else {
                null
            }
            bindRecord(group.latest, isChild = false, groupCount = group.count, expanded = expanded, onToggle = toggle)
        }

        fun bindRecord(
            record: CallRecord,
            isChild: Boolean,
            groupCount: Int,
            expanded: Boolean,
            onToggle: (() -> Unit)?,
        ) {
            val ctx = itemView.context
            val startPad = if (isChild) (36 * ctx.resources.displayMetrics.density).toInt() else 0
            itemView.setPadding(startPad, 0, 0, 0)
            itemView.alpha = if (isChild) 0.92f else 1.0f

            val contact = ContactHelper.getCachedContact(record.phoneNumber)
            val isMissedOrRejected = record.callType == CallType.MISSED || record.callType == CallType.REJECTED

            if (contact != null) {
                tvContactName.text = contact.name
                tvContactName.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (isMissedOrRejected) R.color.cg_missed_call else R.color.cg_text_primary,
                    ),
                )
                tvContactName.visibility = View.VISIBLE
                tvPhoneNumber.text = record.phoneNumber
                tvPhoneNumber.setTextColor(ContextCompat.getColor(ctx, R.color.cg_text_secondary))
            } else {
                tvContactName.visibility = View.GONE
                tvPhoneNumber.text = record.phoneNumber
                tvPhoneNumber.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (isMissedOrRejected) R.color.cg_missed_call else R.color.cg_text_primary,
                    ),
                )
            }

            if (!isChild && groupCount > 1) {
                tvGroupCount.visibility = View.VISIBLE
                tvGroupCount.text = if (expanded) "($groupCount) ▲" else "($groupCount) ▼"
            } else {
                tvGroupCount.visibility = View.GONE
            }

            tvTimestamp.text = dateFormat.format(Date(record.startTimestamp))
            tvAutoEndedBadge.visibility = if (record.autoDisconnected) View.VISIBLE else View.GONE

            val iconRes = when (record.callType) {
                CallType.INCOMING -> R.drawable.ic_call_incoming
                CallType.OUTGOING -> R.drawable.ic_call_outgoing
                CallType.MISSED, CallType.REJECTED -> R.drawable.ic_call_missed
                CallType.UNKNOWN -> R.drawable.ic_call_incoming
            }
            ivDirection.setImageResource(iconRes)

            val mins = record.durationSeconds / 60
            val secs = record.durationSeconds % 60
            val durText = when {
                record.callType == CallType.MISSED -> "Missed"
                record.callType == CallType.REJECTED -> "Declined"
                else -> "%02d:%02d".format(mins, secs)
            }
            tvDuration.text = durText
            tvDuration.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (isMissedOrRejected) R.color.cg_missed_call else R.color.cg_text_secondary,
                ),
            )

            btnCallBack.setOnClickListener { onCallClick(record.phoneNumber) }
            itemView.setOnClickListener {
                if (onToggle != null) {
                    onToggle()
                } else {
                    onRecordDetails(record)
                }
            }
            itemView.setOnLongClickListener {
                onRecordLongPress(record)
                true
            }
        }
    }
}
