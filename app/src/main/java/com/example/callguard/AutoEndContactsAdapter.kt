package com.example.callguard

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class AutoEndContactsAdapter(
    private val onOpenDetails: (AutoEndContact) -> Unit,
    private val onRemove: (AutoEndContact) -> Unit,
) : RecyclerView.Adapter<AutoEndContactsAdapter.ViewHolder>() {

    private var items: List<AutoEndContact> = emptyList()

    fun submitList(list: List<AutoEndContact>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_auto_end_contact, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvInitials: TextView = itemView.findViewById(R.id.tvAutoEndInitials)
        private val tvName: TextView = itemView.findViewById(R.id.tvAutoEndName)
        private val tvNumber: TextView = itemView.findViewById(R.id.tvAutoEndNumber)
        private val btnRemove: Button = itemView.findViewById(R.id.btnAutoEndRemove)

        fun bind(item: AutoEndContact) {
            val contact = ContactHelper.getCachedContact(item.displayNumber)
            val displayName = contact?.name ?: item.displayNumber
            tvName.text = displayName
            tvNumber.text = if (contact != null) item.displayNumber else "Unsaved number"
            tvInitials.text = contact?.name?.firstOrNull()?.uppercaseChar()?.toString() ?: "#"

            itemView.setOnClickListener { onOpenDetails(item) }
            btnRemove.setOnClickListener { onRemove(item) }
        }
    }
}
