package com.example.callguard

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * Displays full details for a contact: photo, favourite toggle, all phone numbers
 * (opening Quick Call Window directly), edit/delete actions, exclusion toggle,
 * and contact-specific call history from Room.
 */
class ContactDetailActivity : AppCompatActivity() {

    private lateinit var btnBack: ImageButton
    private lateinit var btnStar: ImageButton
    private lateinit var btnEdit: Button
    private lateinit var ivAvatar: ImageView
    private lateinit var tvInitials: TextView
    private lateinit var tvName: TextView
    private lateinit var tvAccount: TextView
    private lateinit var layoutNumbers: LinearLayout
    private lateinit var btnExclude: Button
    private lateinit var btnDelete: Button
    private lateinit var layoutHistory: LinearLayout
    private lateinit var tvNoHistory: TextView

    private var contactId: String = ""
    private var currentDetail: ContactHelper.FullContactDetail? = null
    private var pendingWriteAction: (() -> Unit)? = null
    private val dateFormat = SimpleDateFormat("MMM dd, hh:mm a", Locale.getDefault())

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = pendingWriteAction
            pendingWriteAction = null
            if (granted) {
                action?.invoke()
            } else {
                Toast.makeText(this, "Opening system Contacts editor…", Toast.LENGTH_SHORT).show()
                openSystemEditFallback()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_contact_detail)

        contactId = intent.getStringExtra(EXTRA_CONTACT_ID).orEmpty()
        if (contactId.isBlank()) {
            finish()
            return
        }

        btnBack = findViewById(R.id.btnDetailBack)
        btnStar = findViewById(R.id.btnDetailStar)
        btnEdit = findViewById(R.id.btnDetailEdit)
        ivAvatar = findViewById(R.id.ivDetailAvatar)
        tvInitials = findViewById(R.id.tvDetailInitials)
        tvName = findViewById(R.id.tvDetailName)
        tvAccount = findViewById(R.id.tvDetailAccount)
        layoutNumbers = findViewById(R.id.layoutDetailNumbers)
        btnExclude = findViewById(R.id.btnDetailExclude)
        btnDelete = findViewById(R.id.btnDetailDelete)
        layoutHistory = findViewById(R.id.layoutDetailHistory)
        tvNoHistory = findViewById(R.id.tvDetailNoHistory)

        btnBack.setOnClickListener { finish() }

        btnStar.setOnClickListener {
            val detail = currentDetail ?: return@setOnClickListener
            runWithWritePermission {
                val target = !detail.isStarred
                if (ContactHelper.setStarred(this, detail.id, target)) {
                    Toast.makeText(
                        this,
                        if (target) "Added to favourites" else "Removed from favourites",
                        Toast.LENGTH_SHORT,
                    ).show()
                    loadContact()
                }
            }
        }

        btnEdit.setOnClickListener {
            val editIntent = Intent(this, ContactEditorActivity::class.java).apply {
                putExtra(ContactEditorActivity.EXTRA_CONTACT_ID, contactId)
            }
            startActivity(editIntent)
        }

        btnExclude.setOnClickListener {
            val detail = currentDetail ?: return@setOnClickListener
            val nums = detail.numbers.map { it.number }
            if (nums.isEmpty()) return@setOnClickListener
            val policy = CallPolicyRepository.getPolicy()
            val allExcluded = nums.all { n -> policy.excludedNumbers.any { PiiMasker.numbersMatch(n, it) } }
            if (allExcluded) {
                nums.forEach { CallPolicyRepository.removeExcludedNumber(it) }
                Toast.makeText(this, "Removed from exclusions", Toast.LENGTH_SHORT).show()
            } else {
                nums.forEach { CallPolicyRepository.addExcludedNumber(it) }
                Toast.makeText(this, "Excluded from auto-disconnect", Toast.LENGTH_SHORT).show()
            }
            updateExcludeButton(detail)
        }

        btnDelete.setOnClickListener {
            val detail = currentDetail ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("Delete ${detail.name}?")
                .setMessage("This will delete the contact from your device.")
                .setPositiveButton("Delete") { _, _ ->
                    runWithWritePermission {
                        if (ContactHelper.deleteContact(this, detail.id)) {
                            Toast.makeText(this, "Contact deleted", Toast.LENGTH_SHORT).show()
                            finish()
                        } else {
                            Toast.makeText(this, "Could not delete contact", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        loadContact()
    }

    private fun runWithWritePermission(action: () -> Unit) {
        if (ContactHelper.hasWritePermission(this)) {
            action()
        } else {
            pendingWriteAction = action
            writePermissionLauncher.launch(Manifest.permission.WRITE_CONTACTS)
        }
    }

    private fun openSystemEditFallback() {
        try {
            val uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, contactId)
            val intent = Intent(Intent.ACTION_EDIT, uri)
            startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun loadContact() {
        lifecycleScope.launch {
            val detail = ContactHelper.getContactDetailAsync(this@ContactDetailActivity, contactId)
            if (detail == null) {
                Toast.makeText(this@ContactDetailActivity, "Contact not found", Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            currentDetail = detail
            renderDetail(detail)
        }
    }

    private fun renderDetail(detail: ContactHelper.FullContactDetail) {
        tvName.text = detail.name
        if (!detail.accountName.isNullOrBlank()) {
            tvAccount.text = detail.accountName
            tvAccount.visibility = View.VISIBLE
        } else {
            tvAccount.visibility = View.GONE
        }

        btnStar.setColorFilter(
            ContextCompat.getColor(
                this,
                if (detail.isStarred) R.color.cg_primary else R.color.cg_text_secondary,
            ),
        )

        if (!detail.photoUri.isNullOrBlank()) {
            try {
                ivAvatar.setImageURI(Uri.parse(detail.photoUri))
                ivAvatar.visibility = View.VISIBLE
                tvInitials.visibility = View.GONE
            } catch (_: Exception) {
                ivAvatar.visibility = View.GONE
                tvInitials.visibility = View.VISIBLE
                tvInitials.text = detail.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            }
        } else {
            ivAvatar.visibility = View.GONE
            tvInitials.visibility = View.VISIBLE
            tvInitials.text = detail.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        }

        // Phone numbers
        layoutNumbers.removeAllViews()
        val pad = (14 * resources.displayMetrics.density).toInt()
        val marginB = (8 * resources.displayMetrics.density).toInt()
        for (item in detail.numbers) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = marginB }
                setOnClickListener {
                    QuickCallSheet.show(
                        context = this@ContactDetailActivity,
                        phoneNumber = item.number,
                        displayName = detail.name,
                        photoUri = detail.photoUri,
                    )
                }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvNum = TextView(this).apply {
                text = item.number
                setTextColor(ContextCompat.getColor(this@ContactDetailActivity, R.color.cg_text_primary))
                textSize = 15f
            }
            val tvType = TextView(this).apply {
                text = item.typeLabel()
                setTextColor(ContextCompat.getColor(this@ContactDetailActivity, R.color.cg_text_secondary))
                textSize = 12f
            }
            textCol.addView(tvNum)
            textCol.addView(tvType)

            val callIcon = ImageView(this).apply {
                setImageResource(R.drawable.ic_call)
                setColorFilter(ContextCompat.getColor(this@ContactDetailActivity, R.color.cg_primary))
                layoutParams = LinearLayout.LayoutParams(
                    (22 * resources.displayMetrics.density).toInt(),
                    (22 * resources.displayMetrics.density).toInt(),
                )
            }
            row.addView(textCol)
            row.addView(callIcon)
            layoutNumbers.addView(row)
        }

        updateExcludeButton(detail)

        // Contact-specific call history from Room flow
        val allHistory = CallHistoryRepository.historyFlow.value
        val matching = allHistory.filter { rec ->
            detail.numbers.any { PiiMasker.numbersMatch(it.number, rec.phoneNumber) }
        }.take(30)

        layoutHistory.removeAllViews()
        if (matching.isEmpty()) {
            tvNoHistory.visibility = View.VISIBLE
        } else {
            tvNoHistory.visibility = View.GONE
            for (rec in matching) {
                val tv = TextView(this).apply {
                    val dur = "%02d:%02d".format(rec.durationSeconds / 60, rec.durationSeconds % 60)
                    val suffix = if (rec.autoDisconnected) " • Auto-ended" else ""
                    text = "${rec.callType.name.lowercase().replaceFirstChar { it.uppercase() }} • " +
                        "${dateFormat.format(Date(rec.startTimestamp))} • $dur$suffix"
                    setTextColor(
                        ContextCompat.getColor(
                            this@ContactDetailActivity,
                            if (rec.callType == CallType.MISSED || rec.callType == CallType.REJECTED) {
                                R.color.cg_missed_call
                            } else {
                                R.color.cg_text_secondary
                            },
                        ),
                    )
                    textSize = 13f
                    setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, (6 * resources.displayMetrics.density).toInt())
                }
                layoutHistory.addView(tv)
            }
        }
    }

    private fun updateExcludeButton(detail: ContactHelper.FullContactDetail) {
        val policy = CallPolicyRepository.getPolicy()
        val allExcluded = detail.numbers.isNotEmpty() &&
            detail.numbers.all { n -> policy.excludedNumbers.any { PiiMasker.numbersMatch(n.number, it) } }
        btnExclude.text = if (allExcluded) "Remove exclusion" else "Exclude from limit"
    }

    companion object {
        const val EXTRA_CONTACT_ID = "extra_contact_id"
    }
}
