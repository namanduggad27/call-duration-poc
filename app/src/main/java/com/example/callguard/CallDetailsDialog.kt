package com.example.callguard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.ContactsContract
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Displays complete metadata for an individual call record (or expanded summary for a group)
 * with Call, Save Contact, Copy, Share, Exclude, and Delete actions.
 *
 * Deleting removes the record from CallGuard's local Room DB only (never from Android's system CallLog).
 */
object CallDetailsDialog {
    private val dateTimeFormat = SimpleDateFormat("MMM dd, yyyy • hh:mm:ss a", Locale.getDefault())

    fun show(
        context: Context,
        record: CallRecord,
        onCallClick: (String) -> Unit,
        onDeleteRecord: (CallRecord) -> Unit,
    ) {
        val contact = ContactHelper.getCachedContact(record.phoneNumber)
        val title = contact?.name ?: record.phoneNumber

        val message = buildString {
            if (contact != null) {
                appendLine("Number: ${record.phoneNumber}")
            }
            appendLine("Type: ${record.callType.name.lowercase().replaceFirstChar { it.uppercase() }}")
            appendLine("Started: ${dateTimeFormat.format(Date(record.startTimestamp))}")
            record.connectedTimestamp?.let {
                appendLine("Connected: ${dateTimeFormat.format(Date(it))}")
            }
            appendLine("Ended: ${dateTimeFormat.format(Date(record.endTimestamp))}")
            appendLine("Duration: %02d:%02d".format(record.durationSeconds / 60, record.durationSeconds % 60))
            appendLine("Ended by: ${formatReason(record.terminationReason)}")
            record.simAccount?.let { appendLine("SIM: $it") }
            appendLine("Snoozes approved: ${record.snoozeCount}")
            appendLine("Protection active: ${if (record.protectionEnabled) "Yes" else "No"}")
        }

        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("Call" to { onCallClick(record.phoneNumber) })
        if (contact == null && record.phoneNumber != "Unknown") {
            actions.add("Save to contacts" to { openSaveContact(context, record.phoneNumber) })
        }
        actions.add("Copy number" to { copyNumber(context, record.phoneNumber) })
        actions.add("Share number" to { shareNumber(context, record.phoneNumber) })
        if (record.phoneNumber != "Unknown") {
            actions.add("Exclude from CallGuard" to {
                CallPolicyRepository.addExcludedNumber(record.phoneNumber)
                Toast.makeText(context, "Added to excluded numbers", Toast.LENGTH_SHORT).show()
            })
        }
        actions.add("Delete from CallGuard" to {
            confirmDelete(context, record, onDeleteRecord)
        })

        AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message.trimEnd())
            .setPositiveButton("Call") { _, _ -> onCallClick(record.phoneNumber) }
            .setNeutralButton("More…") { _, _ ->
                AlertDialog.Builder(context)
                    .setTitle(title)
                    .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                        actions[which].second()
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    fun showLongPressMenu(
        context: Context,
        record: CallRecord,
        onCallClick: (String) -> Unit,
        onDeleteRecord: (CallRecord) -> Unit,
    ) {
        val contact = ContactHelper.getCachedContact(record.phoneNumber)
        val options = mutableListOf<Pair<String, () -> Unit>>()
        options.add("Call" to { onCallClick(record.phoneNumber) })
        options.add("Copy number" to { copyNumber(context, record.phoneNumber) })
        options.add("Share number" to { shareNumber(context, record.phoneNumber) })
        if (contact == null && record.phoneNumber != "Unknown") {
            options.add("Save to contacts" to { openSaveContact(context, record.phoneNumber) })
        }
        options.add("View call details" to { show(context, record, onCallClick, onDeleteRecord) })
        options.add("Delete from CallGuard" to { confirmDelete(context, record, onDeleteRecord) })

        AlertDialog.Builder(context)
            .setTitle(contact?.name ?: record.phoneNumber)
            .setItems(options.map { it.first }.toTypedArray()) { _, which ->
                options[which].second()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun confirmDelete(
        context: Context,
        record: CallRecord,
        onDeleteRecord: (CallRecord) -> Unit,
    ) {
        AlertDialog.Builder(context)
            .setTitle("Delete call record?")
            .setMessage("This removes the record from CallGuard only. Android's system call log will not be changed.")
            .setPositiveButton("Delete") { _, _ -> onDeleteRecord(record) }
            .setNegativeButton("Cancel", null)
            .show()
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

    fun openSaveContact(context: Context, number: String) {
        try {
            val intent = Intent(context, ContactEditorActivity::class.java).apply {
                putExtra(ContactEditorActivity.EXTRA_PREFILL_NUMBER, number)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            try {
                val fallback = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                    type = ContactsContract.RawContacts.CONTENT_TYPE
                    putExtra(ContactsContract.Intents.Insert.PHONE, number)
                }
                context.startActivity(fallback)
            } catch (_: Exception) {
                Toast.makeText(context, "Unable to open Contacts editor", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun formatReason(reason: TerminationReason): String = when (reason) {
        TerminationReason.USER_ENDED -> "Ended by you"
        TerminationReason.REMOTE_ENDED -> "Ended by other party"
        TerminationReason.PRESENCE_TIMEOUT -> "Auto-ended (no presence response)"
        TerminationReason.REJECTED -> "Declined"
        TerminationReason.MISSED -> "Missed"
        TerminationReason.CONNECTION_FAILED -> "Connection failed"
        TerminationReason.UNKNOWN -> "Unknown"
    }
}
