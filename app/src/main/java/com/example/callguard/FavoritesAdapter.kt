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

        private val avatarTints = intArrayOf(
            Color.parseColor("#D5E2F5"), // soft primary blue
            Color.parseColor("#EDE0D4"), // warm sand
            Color.parseColor("#D8E6F2"), // pale sky
            Color.parseColor("#D7EBDF"), // soft mint
            Color.parseColor("#E8DEF0"), // soft lavender
        )

        private fun showInitials(name: String) {
            ivFavAvatar.visibility = View.GONE
            tvFavInitials.visibility = View.VISIBLE
            tvFavInitials.clipToOutline = true
            val initial = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            tvFavInitials.text = initial
            val index = (name.hashCode() and Int.MAX_VALUE) % avatarTints.size
            tvFavInitials.backgroundTintList = ColorStateList.valueOf(avatarTints[index])
        }
    }
}
