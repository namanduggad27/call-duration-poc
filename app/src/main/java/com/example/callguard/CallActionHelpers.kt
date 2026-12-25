package com.example.callguard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Shared call & caller utility helpers (migrated from the deprecated CallDetailsDialog modal).
 */
object CallActionHelpers {

    fun formatTerminationReason(reason: TerminationReason): String = when (reason) {
        TerminationReason.USER_ENDED -> "Ended by you"
        TerminationReason.REMOTE_ENDED -> "Ended by other party"
        TerminationReason.PRESENCE_TIMEOUT -> "Auto-ended (no presence response)"
        TerminationReason.REJECTED -> "Declined"
        TerminationReason.MISSED -> "Missed"
        TerminationReason.CONNECTION_FAILED -> "Connection failed"
        TerminationReason.UNKNOWN -> "Unknown"
    }

    fun copyNumber(context: Context, number: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Phone Number", number))
        Toast.makeText(context, "Number copied", Toast.LENGTH_SHORT).show()
    }

    fun shareNumber(context: Context, number: String) {
        val intent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, number)
        context.startActivity(Intent.createChooser(intent, "Share number"))
    }

    fun openSms(context: Context, number: String) {
        if (PhoneNumberNormalizer.isPrivateOrUnavailable(number)) {
            Toast.makeText(context, "Cannot message this number", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$number"))
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "Unable to open SMS app", Toast.LENGTH_SHORT).show()
        }
    }

    fun confirmDeleteLocalRecord(
        context: Context,
        record: CallRecord,
        onDeleted: (() -> Unit)? = null,
    ) {
        AlertDialog.Builder(context)
            .setTitle("Delete call record?")
            .setMessage("This removes the record from CallGuard only. Android's system call log will not be changed.")
            .setPositiveButton("Delete") { _, _ ->
                CallHistoryRepository.deleteRecord(record)
                onDeleted?.invoke()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showLongPressMenu(
        context: Context,
        record: CallRecord,
        onCallClick: (String) -> Unit,
        onOpenDetails: (CallRecord) -> Unit,
        onOpenHistory: (CallRecord) -> Unit,
    ) {
        val contact = ContactHelper.getCachedContact(record.phoneNumber)
        val isDialable = !PhoneNumberNormalizer.isPrivateOrUnavailable(record.phoneNumber)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (isDialable) {
            options.add("Call" to { onCallClick(record.phoneNumber) })
            options.add("Message" to { openSms(context, record.phoneNumber) })
            options.add("Copy number" to { copyNumber(context, record.phoneNumber) })
            options.add("Share number" to { shareNumber(context, record.phoneNumber) })
        }
        options.add("View history" to { onOpenHistory(record) })
        options.add("Caller details" to { onOpenDetails(record) })
        if (isDialable && contact == null) {
            options.add("Save to contacts" to {
                context.startActivity(
                    Intent(context, ContactEditorActivity::class.java).apply {
                        putExtra(ContactEditorActivity.EXTRA_PREFILL_NUMBER, record.phoneNumber)
                    },
                )
            })
        }
        options.add("Delete from CallGuard" to { confirmDeleteLocalRecord(context, record) })

        AlertDialog.Builder(context)
            .setTitle(contact?.name ?: record.phoneNumber)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
