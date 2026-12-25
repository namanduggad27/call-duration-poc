package com.example.callguard

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Call log adapter with 3 independent tap targets (each >= 48x48dp):
 * - Caller avatar/logo -> open unified CallerDetailActivity
 * - Row body -> expand/collapse single inline dropdown (History · Message · Details)
 * - Trailing phone icon -> open QuickCallSheet directly
 *
 * Uses stable [CallHistoryGroup.groupKey] (never RecyclerView positions) to track the expanded row.
 */
class CallHistoryAdapter(
    private val onCallClick: (String) -> Unit,
    private val onAvatarClick: (CallRecord) -> Unit,
    private val onHistoryClick: (CallRecord) -> Unit,
    private val onMessageClick: (String) -> Unit,
    private val onRecordLongPress: (CallRecord) -> Unit,
) : RecyclerView.Adapter<CallHistoryAdapter.ViewHolder>() {

    private var groups: List<CallHistoryGroup> = emptyList()
    private var expandedGroupKey: String? = null
    private val dateFormat = SimpleDateFormat("MMM dd, hh:mm a", Locale.getDefault())

    private val lightAvatarTints = intArrayOf(
        Color.parseColor("#D5E2F5"),
        Color.parseColor("#EDE0D4"),
        Color.parseColor("#D8E6F2"),
        Color.parseColor("#D7EBDF"),
        Color.parseColor("#E8DEF0"),
    )

    private val darkAvatarTints = intArrayOf(
        Color.parseColor("#1E3A5F"),
        Color.parseColor("#3B2F2F"),
        Color.parseColor("#1F3B4D"),
        Color.parseColor("#1F3A31"),
        Color.parseColor("#332944"),
    )

    fun submitList(newRecords: List<CallRecord>) {
        groups = CallHistoryGrouper.groupConsecutive(newRecords)
        // Clear expansion if that stable groupKey no longer exists after filtering/deletion.
        if (expandedGroupKey != null && groups.none { it.groupKey == expandedGroupKey }) {
            expandedGroupKey = null
        }
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_call_history, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(groups[position])
    }

    override fun getItemCount(): Int = groups.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val rowMain: LinearLayout = itemView.findViewById(R.id.rowCallLogMain)
        private val containerAvatar: FrameLayout = itemView.findViewById(R.id.containerCallerAvatar)
        private val ivAvatar: ImageView = itemView.findViewById(R.id.ivCallerLogAvatar)
        private val tvInitials: TextView = itemView.findViewById(R.id.tvCallerLogInitials)

        private val tvContactName: TextView = itemView.findViewById(R.id.tvContactName)
        private val tvGroupCount: TextView = itemView.findViewById(R.id.tvGroupCount)
        private val tvPhoneNumber: TextView = itemView.findViewById(R.id.tvPhoneNumber)
        private val ivDirection: ImageView = itemView.findViewById(R.id.ivDirection)
        private val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)
        private val tvDuration: TextView = itemView.findViewById(R.id.tvDuration)
        private val tvAutoEndedBadge: TextView = itemView.findViewById(R.id.tvAutoEndedBadge)
        private val btnCallBack: ImageButton = itemView.findViewById(R.id.btnCallBack)

        private val layoutExpanded: LinearLayout = itemView.findViewById(R.id.layoutExpandedActions)
        private val btnHistory: Button = itemView.findViewById(R.id.btnDropdownHistory)
        private val btnMessage: Button = itemView.findViewById(R.id.btnDropdownMessage)
        private val btnDetails: Button = itemView.findViewById(R.id.btnDropdownDetails)

        fun bind(group: CallHistoryGroup) {
            val ctx = itemView.context
            val record = group.latest
            val contact = ContactHelper.getCachedContact(record.phoneNumber)
            val isMissedOrRejected = record.callType == CallType.MISSED || record.callType == CallType.REJECTED
            val isPrivate = PhoneNumberNormalizer.isPrivateOrUnavailable(record.phoneNumber)

            // Avatar / Logo
            if (!contact?.photoUri.isNullOrBlank()) {
                try {
                    ivAvatar.setImageURI(Uri.parse(contact!!.photoUri))
                    ivAvatar.visibility = View.VISIBLE
                    tvInitials.visibility = View.GONE
                } catch (_: Exception) {
                    bindInitials(contact?.name, isPrivate)
                }
            } else {
                bindInitials(contact?.name, isPrivate)
            }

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

            if (group.count > 1) {
                tvGroupCount.visibility = View.VISIBLE
                tvGroupCount.text = "(${group.count})"
            } else {
                tvGroupCount.visibility = View.GONE
            }

            ivDirection.setImageResource(
                when (record.callType) {
                    CallType.INCOMING -> R.drawable.ic_call_incoming
                    CallType.OUTGOING -> R.drawable.ic_call_outgoing
                    CallType.MISSED, CallType.REJECTED -> R.drawable.ic_call_missed
                    CallType.UNKNOWN -> R.drawable.ic_call_incoming
                },
            )
            tvTimestamp.text = dateFormat.format(Date(record.startTimestamp))

            val mins = record.durationSeconds / 60
            val secs = record.durationSeconds % 60
            tvDuration.text = when {
                record.callType == CallType.MISSED -> "• Missed"
                record.callType == CallType.REJECTED -> "• Declined"
                else -> "• %02d:%02d".format(mins, secs)
            }
            tvDuration.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (isMissedOrRejected) R.color.cg_missed_call else R.color.cg_text_secondary,
                ),
            )
            // Show Auto-ended strictly when the represented call was auto-disconnected.
            tvAutoEndedBadge.visibility = if (record.autoDisconnected) View.VISIBLE else View.GONE

            // Inline dropdown visibility tracked by stable groupKey.
            val isExpanded = expandedGroupKey == group.groupKey
            layoutExpanded.visibility = if (isExpanded) View.VISIBLE else View.GONE
            btnMessage.visibility = if (isPrivate) View.GONE else View.VISIBLE
            btnCallBack.visibility = if (isPrivate) View.INVISIBLE else View.VISIBLE

            // 1. Avatar tap -> full-screen Caller Details
            containerAvatar.setOnClickListener { onAvatarClick(record) }

            // 2. Row body tap -> expand/collapse inline dropdown (only one row open at a time)
            rowMain.setOnClickListener {
                expandedGroupKey = if (expandedGroupKey == group.groupKey) null else group.groupKey
                notifyDataSetChanged()
            }

            // 3. Phone icon tap -> Quick Call Window
            btnCallBack.setOnClickListener { onCallClick(record.phoneNumber) }

            // 4. Dropdown actions
            btnHistory.setOnClickListener { onHistoryClick(record) }
            btnMessage.setOnClickListener { onMessageClick(record.phoneNumber) }
            btnDetails.setOnClickListener { onAvatarClick(record) }

            // 5. Long press -> contextual actions
            rowMain.setOnLongClickListener {
                onRecordLongPress(record)
                true
            }
        }

        private fun bindInitials(contactName: String?, isPrivate: Boolean) {
            ivAvatar.visibility = View.GONE
            tvInitials.visibility = View.VISIBLE
            val label = when {
                !contactName.isNullOrBlank() -> contactName.first().uppercaseChar().toString()
                isPrivate -> "?"
                else -> "#"
            }
            tvInitials.text = label
            val isDark = (itemView.context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            val palette = if (isDark) darkAvatarTints else lightAvatarTints
            val seed = (contactName ?: label).hashCode() and Int.MAX_VALUE
            tvInitials.backgroundTintList = ColorStateList.valueOf(palette[seed % palette.size])
        }
    }
}
