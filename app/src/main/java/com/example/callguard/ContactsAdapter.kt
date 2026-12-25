package com.example.callguard

import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class ContactsAdapter(
    private val onContactOpen: (ContactHelper.ContactItem) -> Unit,
    private val onCallClick: (ContactHelper.ContactItem) -> Unit,
) : RecyclerView.Adapter<ContactsAdapter.ViewHolder>() {

    private var contacts: List<ContactHelper.ContactItem> = emptyList()

    fun submitList(list: List<ContactHelper.ContactItem>) {
        contacts = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_contact_search, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(contacts[position])
    }

    override fun getItemCount(): Int = contacts.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivAvatar: ImageView = itemView.findViewById(R.id.ivSearchAvatar)
        private val tvInitials: TextView = itemView.findViewById(R.id.tvSearchInitials)
        private val tvName: TextView = itemView.findViewById(R.id.tvSearchName)
        private val tvNumber: TextView = itemView.findViewById(R.id.tvSearchNumber)
        private val btnCall: ImageButton = itemView.findViewById(R.id.btnSearchCall)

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

        fun bind(item: ContactHelper.ContactItem) {
            tvName.text = item.name
            val extraCount = (item.allNumbers.size - 1).coerceAtLeast(0)
            tvNumber.text = if (extraCount > 0) {
                "${item.phoneNumber} (+$extraCount more)"
            } else {
                item.phoneNumber
            }

            if (!item.photoUri.isNullOrBlank()) {
                ivAvatar.visibility = View.VISIBLE
                tvInitials.visibility = View.GONE
                try {
                    ivAvatar.setImageURI(Uri.parse(item.photoUri))
                } catch (_: Exception) {
                    showInitials(item.name)
                }
            } else {
                showInitials(item.name)
            }

            itemView.setOnClickListener { onContactOpen(item) }
            btnCall.setOnClickListener { onCallClick(item) }
        }

        private fun showInitials(name: String) {
            ivAvatar.visibility = View.GONE
            tvInitials.visibility = View.VISIBLE
            tvInitials.text = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            val isDark = (itemView.context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val palette = if (isDark) darkAvatarTints else lightAvatarTints
            val idx = (name.hashCode() and Int.MAX_VALUE) % palette.size
            tvInitials.backgroundTintList = ColorStateList.valueOf(palette[idx])
        }
    }
}
