package com.example.callguard

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.ContactsContract
import android.text.InputType
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Create / Edit contact screen supporting multiple phone numbers & favourite flag.
 * - Uses WRITE_CONTACTS for seamless in-app editing (respecting existing raw contact account).
 * - Falls back gracefully to system Contacts editor intent if WRITE_CONTACTS is denied.
 */
class ContactEditorActivity : AppCompatActivity() {

    private lateinit var btnBack: ImageButton
    private lateinit var tvTitle: TextView
    private lateinit var etName: EditText
    private lateinit var layoutNumbers: LinearLayout
    private lateinit var btnAddNumber: Button
    private lateinit var swStar: SwitchCompat
    private lateinit var btnSave: Button

    private var editContactId: String? = null
    private var editRawContactId: Long? = null
    private val numberRows = mutableListOf<Pair<EditText, Spinner>>()

    private val typeOptions = listOf(
        "Mobile" to ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
        "Home" to ContactsContract.CommonDataKinds.Phone.TYPE_HOME,
        "Work" to ContactsContract.CommonDataKinds.Phone.TYPE_WORK,
        "Other" to ContactsContract.CommonDataKinds.Phone.TYPE_OTHER,
    )

    private val writePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                performSave()
            } else {
                openSystemEditorFallback()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_contact_editor)

        btnBack = findViewById(R.id.btnEditorBack)
        tvTitle = findViewById(R.id.tvEditorTitle)
        etName = findViewById(R.id.etEditorName)
        layoutNumbers = findViewById(R.id.layoutEditorNumbers)
        btnAddNumber = findViewById(R.id.btnEditorAddNumber)
        swStar = findViewById(R.id.swEditorStar)
        btnSave = findViewById(R.id.btnEditorSave)

        editContactId = intent.getStringExtra(EXTRA_CONTACT_ID)
        val prefillNumber = intent.getStringExtra(EXTRA_PREFILL_NUMBER).orEmpty()

        btnBack.setOnClickListener { finish() }
        btnAddNumber.setOnClickListener { addNumberRow("", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE) }
        btnSave.setOnClickListener {
            if (ContactHelper.hasWritePermission(this)) {
                performSave()
            } else {
                writePermissionLauncher.launch(Manifest.permission.WRITE_CONTACTS)
            }
        }

        if (!editContactId.isNullOrBlank()) {
            tvTitle.text = "Edit contact"
            lifecycleScope.launch {
                val detail = ContactHelper.getContactDetailAsync(this@ContactEditorActivity, editContactId!!)
                if (detail != null) {
                    editRawContactId = detail.primaryRawContactId
                    etName.setText(detail.name)
                    swStar.isChecked = detail.isStarred
                    if (detail.numbers.isNotEmpty()) {
                        for (n in detail.numbers) addNumberRow(n.number, n.type)
                    } else {
                        addNumberRow("", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    }
                } else {
                    addNumberRow("", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                }
            }
        } else {
            tvTitle.text = "New contact"
            addNumberRow(prefillNumber, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        }
    }

    private fun addNumberRow(initialNumber: String, initialType: Int) {
        val marginB = (8 * resources.displayMetrics.density).toInt()
        val padH = (12 * resources.displayMetrics.density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = marginB }
        }
        val et = EditText(this).apply {
            setText(initialNumber)
            hint = "Phone number"
            inputType = InputType.TYPE_CLASS_PHONE
            setBackgroundResource(R.drawable.bg_input_field)
            setTextColor(ContextCompat.getColor(this@ContactEditorActivity, R.color.cg_text_primary))
            setHintTextColor(ContextCompat.getColor(this@ContactEditorActivity, R.color.cg_text_secondary))
            textSize = 14f
            setPadding(padH, 0, padH, 0)
            layoutParams = LinearLayout.LayoutParams(
                0,
                (46 * resources.displayMetrics.density).toInt(),
                1.4f,
            )
        }
        val spn = Spinner(this).apply {
            setBackgroundResource(R.drawable.bg_dropdown_field)
            adapter = ArrayAdapter(
                this@ContactEditorActivity,
                android.R.layout.simple_spinner_dropdown_item,
                typeOptions.map { it.first },
            )
            val idx = typeOptions.indexOfFirst { it.second == initialType }.coerceAtLeast(0)
            setSelection(idx)
            layoutParams = LinearLayout.LayoutParams(
                0,
                (46 * resources.displayMetrics.density).toInt(),
                1f,
            ).apply { marginStart = (8 * resources.displayMetrics.density).toInt() }
        }
        row.addView(et)
        row.addView(spn)
        layoutNumbers.addView(row)
        numberRows.add(et to spn)
    }

    private fun performSave() {
        val name = etName.text.toString().trim()
        if (name.isEmpty()) {
            Toast.makeText(this, "Enter a contact name", Toast.LENGTH_SHORT).show()
            return
        }
        val numbers = numberRows.mapNotNull { (et, spn) ->
            val raw = et.text.toString().trim()
            if (raw.isEmpty()) return@mapNotNull null
            val type = typeOptions.getOrNull(spn.selectedItemPosition)?.second
                ?: ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
            ContactHelper.LabeledNumber(raw, type)
        }
        if (numbers.isEmpty()) {
            Toast.makeText(this, "Enter at least one phone number", Toast.LENGTH_SHORT).show()
            return
        }

        val ok = if (!editContactId.isNullOrBlank() && editRawContactId != null) {
            ContactHelper.updateRawContact(
                this,
                editRawContactId!!,
                editContactId!!,
                name,
                numbers,
                swStar.isChecked,
            )
        } else {
            ContactHelper.createContact(this, name, numbers, swStar.isChecked)
        }

        if (ok) {
            Toast.makeText(this, "Contact saved", Toast.LENGTH_SHORT).show()
            finish()
        } else {
            Toast.makeText(this, "Could not save contact", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openSystemEditorFallback() {
        try {
            val number = numberRows.firstOrNull()?.first?.text?.toString()?.trim().orEmpty()
            val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                type = ContactsContract.RawContacts.CONTENT_TYPE
                putExtra(ContactsContract.Intents.Insert.NAME, etName.text.toString().trim())
                if (number.isNotEmpty()) {
                    putExtra(ContactsContract.Intents.Insert.PHONE, number)
                }
            }
            startActivity(intent)
            finish()
        } catch (_: Exception) {
            Toast.makeText(this, "Contacts permission required to save", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_CONTACT_ID = "extra_contact_id"
        const val EXTRA_PREFILL_NUMBER = "extra_prefill_number"
    }
}
