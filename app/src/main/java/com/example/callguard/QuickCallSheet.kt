package com.example.callguard

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.telecom.PhoneAccountHandle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDialog
import androidx.core.content.ContextCompat

/**
 * Compact rounded AppCompatDialog opened whenever a user taps any number or contact to call.
 * - Never redirects to the Keypad tab.
 * - Lets user pick a phone number (when multiple) and SIM (when dual-SIM) with optional "Remember SIM".
 * - Prevents duplicate rapid call placement via [CallPlacementController].
 * - Closes on successful handoff to Telecom; keeps user on original screen if cancelled.
 */
object QuickCallSheet {

    data class NumberOption(
        val number: String,
        val label: String? = null,
    )

    fun show(
        context: Context,
        phoneNumber: String,
        displayName: String? = null,
        photoUri: String? = null,
        onPermissionNeeded: (() -> Unit)? = null,
    ) {
        showMulti(
            context = context,
            numbers = listOf(NumberOption(phoneNumber)),
            displayName = displayName,
            photoUri = photoUri,
            onPermissionNeeded = onPermissionNeeded,
        )
    }

    fun showMulti(
        context: Context,
        numbers: List<NumberOption>,
        displayName: String? = null,
        photoUri: String? = null,
        onPermissionNeeded: (() -> Unit)? = null,
    ) {
        if (numbers.isEmpty()) return
        val initialNumber = numbers.first().number

        // Preserve Android's emergency calling flow without intermediate prompts.
        if (CallPlacementController.isEmergencyNumber(initialNumber)) {
            when (val res = CallPlacementController.placeCall(context, initialNumber)) {
                is PlacementResult.Failed ->
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                else -> Unit
            }
            return
        }

        val view = LayoutInflater.from(context).inflate(R.layout.dialog_quick_call, null)
        val dialog = AppCompatDialog(context)
        dialog.setContentView(view)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(
                (context.resources.displayMetrics.widthPixels * 0.90).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setGravity(Gravity.CENTER)
        }

        val ivAvatar = view.findViewById<ImageView>(R.id.ivQuickCallAvatar)
        val tvInitials = view.findViewById<TextView>(R.id.tvQuickCallInitials)
        val tvName = view.findViewById<TextView>(R.id.tvQuickCallName)
        val tvNumber = view.findViewById<TextView>(R.id.tvQuickCallNumber)
        val layoutNumbers = view.findViewById<LinearLayout>(R.id.layoutQuickCallNumbers)
        val layoutSimSection = view.findViewById<LinearLayout>(R.id.layoutQuickCallSimSection)
        val layoutSimList = view.findViewById<LinearLayout>(R.id.layoutQuickCallSimList)
        val cbRemember = view.findViewById<CheckBox>(R.id.cbRememberSim)
        val tvError = view.findViewById<TextView>(R.id.tvQuickCallError)
        val btnCancel = view.findViewById<Button>(R.id.btnQuickCallCancel)
        val btnCall = view.findViewById<Button>(R.id.btnQuickCallPlace)

        val resolvedContact = if (displayName == null) ContactHelper.getCachedContact(initialNumber) else null
        val finalName = displayName ?: resolvedContact?.name ?: "Unsaved number"
        val finalPhoto = photoUri ?: resolvedContact?.photoUri

        tvName.text = finalName
        var selectedNumber = initialNumber
        tvNumber.text = selectedNumber

        if (!finalPhoto.isNullOrBlank()) {
            try {
                ivAvatar.setImageURI(Uri.parse(finalPhoto))
                ivAvatar.visibility = View.VISIBLE
                tvInitials.visibility = View.GONE
            } catch (_: Exception) {
                showInitials(ivAvatar, tvInitials, finalName)
            }
        } else {
            showInitials(ivAvatar, tvInitials, finalName)
        }

        val availableAccounts = CallPlacementController.getAvailableAccounts(context)
        val enabledAccounts = availableAccounts.filter { it.isAvailable }
        val deviceDefault = CallPlacementController.getDeviceDefaultAccount(context)
        var selectedHandle: PhoneAccountHandle? = SimPreferenceRepository.resolveHandleForCall(
            phoneNumber = selectedNumber,
            manualHandle = null,
            deviceDefaultHandle = deviceDefault,
            availableAccounts = availableAccounts,
        )
        if (selectedHandle == null && enabledAccounts.size == 1) {
            selectedHandle = enabledAccounts.first().handle
        }

        fun renderSimChoices() {
            if (availableAccounts.size < 2) {
                layoutSimSection.visibility = View.GONE
                return
            }
            layoutSimSection.visibility = View.VISIBLE
            layoutSimList.removeAllViews()
            val padH = (12 * context.resources.displayMetrics.density).toInt()
            val padV = (10 * context.resources.displayMetrics.density).toInt()
            val marginB = (8 * context.resources.displayMetrics.density).toInt()

            val remembered = SimPreferenceRepository.getRememberedIdentity(selectedNumber)
            if (remembered != null) {
                cbRemember.isChecked = true
            }

            for (account in availableAccounts) {
                val id = AccountIdentity.fromHandle(account.handle)
                val isSelected = selectedHandle?.let { AccountIdentity.fromHandle(it) == id } == true

                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, padV)
                    setBackgroundResource(
                        if (isSelected) R.drawable.bg_sim_option_selected
                        else R.drawable.bg_sim_option_unselected,
                    )
                    alpha = if (account.isAvailable) 1.0f else 0.5f
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = marginB }
                    setOnClickListener {
                        if (!account.isAvailable) {
                            tvError.text = "${account.label} is currently unavailable."
                            tvError.visibility = View.VISIBLE
                            return@setOnClickListener
                        }
                        tvError.visibility = View.GONE
                        selectedHandle = account.handle
                        renderSimChoices()
                    }
                }
                val title = TextView(context).apply {
                    text = if (account.isAvailable) account.label else "${account.label} (Unavailable)"
                    setTextColor(
                        ContextCompat.getColor(
                            context,
                            if (isSelected) R.color.cg_primary else R.color.cg_text_primary,
                        ),
                    )
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                row.addView(title)

                if (!account.subText.isNullOrBlank()) {
                    val sub = TextView(context).apply {
                        text = account.subText
                        setTextColor(ContextCompat.getColor(context, R.color.cg_text_secondary))
                        textSize = 12f
                    }
                    row.addView(sub)
                }
                layoutSimList.addView(row)
            }
        }

        if (numbers.size > 1) {
            layoutNumbers.visibility = View.VISIBLE
            fun renderNumberChoices() {
                layoutNumbers.removeAllViews()
                val padH = (12 * context.resources.displayMetrics.density).toInt()
                val padV = (8 * context.resources.displayMetrics.density).toInt()
                val marginB = (6 * context.resources.displayMetrics.density).toInt()
                for (opt in numbers) {
                    val isSelected = opt.number == selectedNumber
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(padH, padV, padH, padV)
                        setBackgroundResource(
                            if (isSelected) R.drawable.bg_sim_option_selected
                            else R.drawable.bg_sim_option_unselected,
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { bottomMargin = marginB }
                        setOnClickListener {
                            selectedNumber = opt.number
                            tvNumber.text = selectedNumber
                            selectedHandle = SimPreferenceRepository.resolveHandleForCall(
                                phoneNumber = selectedNumber,
                                manualHandle = null,
                                deviceDefaultHandle = deviceDefault,
                                availableAccounts = availableAccounts,
                            ) ?: if (enabledAccounts.size == 1) enabledAccounts.first().handle else null
                            renderNumberChoices()
                            renderSimChoices()
                        }
                    }
                    val tv = TextView(context).apply {
                        text = if (!opt.label.isNullOrBlank()) "${opt.label}: ${opt.number}" else opt.number
                        setTextColor(ContextCompat.getColor(context, R.color.cg_text_primary))
                        textSize = 13f
                    }
                    row.addView(tv)
                    layoutNumbers.addView(row)
                }
            }
            renderNumberChoices()
        }

        renderSimChoices()

        btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        btnCall.setOnClickListener {
            if (availableAccounts.size >= 2 && selectedHandle == null) {
                tvError.text = "Please choose a SIM card to place this call."
                tvError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            btnCall.isEnabled = false
            btnCall.alpha = 0.6f
            tvError.visibility = View.GONE

            val result = CallPlacementController.placeCall(
                context = context,
                rawNumber = selectedNumber,
                selectedHandle = selectedHandle,
                rememberSim = availableAccounts.size >= 2 && cbRemember.isChecked,
            )

            when (result) {
                is PlacementResult.HandedOffToTelecom -> {
                    dialog.dismiss()
                }
                is PlacementResult.Debounced -> {
                    btnCall.isEnabled = true
                    btnCall.alpha = 1.0f
                }
                is PlacementResult.MissingCallPermission -> {
                    btnCall.isEnabled = true
                    btnCall.alpha = 1.0f
                    tvError.text = "Grant Phone permission to place calls."
                    tvError.visibility = View.VISIBLE
                    onPermissionNeeded?.invoke()
                }
                is PlacementResult.RoleNotHeld -> {
                    btnCall.isEnabled = true
                    btnCall.alpha = 1.0f
                    tvError.text = "Set CallGuard as your default phone app first."
                    tvError.visibility = View.VISIBLE
                }
                is PlacementResult.SimUnavailable -> {
                    btnCall.isEnabled = true
                    btnCall.alpha = 1.0f
                    tvError.text = result.message
                    tvError.visibility = View.VISIBLE
                }
                is PlacementResult.InvalidNumber -> {
                    btnCall.isEnabled = true
                    btnCall.alpha = 1.0f
                    tvError.text = "Invalid phone number."
                    tvError.visibility = View.VISIBLE
                }
                is PlacementResult.Failed -> {
                    btnCall.isEnabled = true
                    btnCall.alpha = 1.0f
                    tvError.text = result.message
                    tvError.visibility = View.VISIBLE
                }
            }
        }

        dialog.show()
    }

    private fun showInitials(ivAvatar: ImageView, tvInitials: TextView, name: String) {
        ivAvatar.visibility = View.GONE
        tvInitials.visibility = View.VISIBLE
        val initial = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        tvInitials.text = initial
    }
}
