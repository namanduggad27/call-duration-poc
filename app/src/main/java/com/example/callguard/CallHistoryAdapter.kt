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

class CallHistoryAdapter(
    private var records: List<CallRecord> = emptyList(),
    private val onCallClick: (String) -> Unit,
) : RecyclerView.Adapter<CallHistoryAdapter.ViewHolder>() {

    private val dateFormat = SimpleDateFormat("MMM dd, hh:mm a", Locale.getDefault())

    fun submitList(newRecords: List<CallRecord>) {
        records = newRecords
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_call_history, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(records[position])
    }

    override fun getItemCount(): Int = records.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivDirection: ImageView = itemView.findViewById(R.id.ivDirection)
        private val tvContactName: TextView = itemView.findViewById(R.id.tvContactName)
        private val tvPhoneNumber: TextView = itemView.findViewById(R.id.tvPhoneNumber)
        private val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)
        private val tvDuration: TextView = itemView.findViewById(R.id.tvDuration)
        private val btnCallBack: ImageButton = itemView.findViewById(R.id.btnCallBack)

        fun bind(record: CallRecord) {
            // Fast cache-only lookup to avoid blocking main thread during scroll.
            val contact = ContactHelper.getCachedContact(record.phoneNumber)
            val isMissedOrRejected = record.callType == CallType.MISSED || record.callType == CallType.REJECTED

            if (contact != null) {
                tvContactName.text = contact.name
                tvContactName.setTextColor(
                    ContextCompat.getColor(
                        itemView.context,
                        if (isMissedOrRejected) R.color.cg_missed_call else R.color.cg_text_primary,
                    ),
                )
                tvContactName.visibility = View.VISIBLE
                tvPhoneNumber.text = record.phoneNumber
                tvPhoneNumber.setTextColor(ContextCompat.getColor(itemView.context, R.color.cg_text_secondary))
            } else {
                tvContactName.visibility = View.GONE
                tvPhoneNumber.text = record.phoneNumber
                tvPhoneNumber.setTextColor(
                    ContextCompat.getColor(
                        itemView.context,
                        if (isMissedOrRejected) R.color.cg_missed_call else R.color.cg_text_primary,
                    ),
                )
            }

            tvTimestamp.text = dateFormat.format(Date(record.startTimestamp))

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
                record.terminationReason == TerminationReason.PRESENCE_TIMEOUT ->
                    "%02d:%02d (Auto-ended)".format(mins, secs)
                record.callType == CallType.MISSED -> "Missed"
                record.callType == CallType.REJECTED -> "Declined"
                else -> "%02d:%02d".format(mins, secs)
            }
            tvDuration.text = durText
            tvDuration.setTextColor(
                ContextCompat.getColor(
                    itemView.context,
                    if (isMissedOrRejected) R.color.cg_missed_call else R.color.cg_text_secondary,
                ),
            )

            btnCallBack.setOnClickListener { onCallClick(record.phoneNumber) }
            itemView.setOnClickListener { onCallClick(record.phoneNumber) }
        }
    }
}
