package com.example.callguard

import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class FavoritesAdapter(
    private var favorites: List<ContactHelper.ContactItem> = emptyList(),
    private val onContactClick: (String) -> Unit,
) : RecyclerView.Adapter<FavoritesAdapter.ViewHolder>() {

    fun submitList(newFavorites: List<ContactHelper.ContactItem>) {
        favorites = newFavorites
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_favorite_contact, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(favorites[position])
    }

    override fun getItemCount(): Int = favorites.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivFavAvatar: ImageView = itemView.findViewById(R.id.ivFavAvatar)
        private val tvFavInitials: TextView = itemView.findViewById(R.id.tvFavInitials)
        private val tvFavName: TextView = itemView.findViewById(R.id.tvFavName)

        fun bind(item: ContactHelper.ContactItem) {
            tvFavName.text = item.name

            if (!item.photoUri.isNullOrBlank()) {
                ivFavAvatar.visibility = View.VISIBLE
                tvFavInitials.visibility = View.GONE
                ivFavAvatar.setPadding(0, 0, 0, 0)
                ivFavAvatar.clipToOutline = true
                ivFavAvatar.scaleType = ImageView.ScaleType.CENTER_CROP
                try {
                    ivFavAvatar.setImageURI(Uri.parse(item.photoUri))
                } catch (_: Exception) {
                    showInitials(item.name)
                }
            } else {
                showInitials(item.name)
            }

            itemView.setOnClickListener { onContactClick(item.phoneNumber) }
        }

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

        private fun showInitials(name: String) {
            ivFavAvatar.visibility = View.GONE
            tvFavInitials.visibility = View.VISIBLE
            tvFavInitials.clipToOutline = true
            val initial = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            tvFavInitials.text = initial
            val isDark = (itemView.context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val palette = if (isDark) darkAvatarTints else lightAvatarTints
            val index = (name.hashCode() and Int.MAX_VALUE) % palette.size
            tvFavInitials.backgroundTintList = ColorStateList.valueOf(palette[index])
        }
    }
}
