package com.example.callguard

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch

/**
 * Dedicated management screen for the opt-in Automatic Call Ending List.
 * Synchronized in real time with CallerDetailActivity via AutoEndContactRepository.
 */
class AutoEndContactsActivity : AppCompatActivity() {

    private lateinit var etSearch: EditText
    private lateinit var btnAddContact: Button
    private lateinit var btnAddNumber: Button
    private lateinit var tvCount: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var rvContacts: RecyclerView
    private lateinit var adapter: AutoEndContactsAdapter

    private var allItems: List<AutoEndContact> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AutoEndContactRepository.init(this)
        setContentView(R.layout.activity_auto_end_contacts)

        findViewById<ImageButton>(R.id.btnAutoEndBack).setOnClickListener { finish() }
        etSearch = findViewById(R.id.etSearchAutoEnd)
        btnAddContact = findViewById(R.id.btnAutoEndAddContact)
        btnAddNumber = findViewById(R.id.btnAutoEndAddNumber)
        tvCount = findViewById(R.id.tvAutoEndCount)
        tvEmpty = findViewById(R.id.tvAutoEndEmpty)
        rvContacts = findViewById(R.id.rvAutoEndContacts)

        adapter = AutoEndContactsAdapter(
            onOpenDetails = { item ->
                val intent = Intent(this, CallerDetailActivity::class.java).apply {
                    putExtra(CallerDetailActivity.EXTRA_PHONE_NUMBER, item.displayNumber)
                    if (!item.contactLookupKey.isNullOrBlank()) {
                        putExtra(CallerDetailActivity.EXTRA_CONTACT_LOOKUP_KEY, item.contactLookupKey)
                    }
                }
                startActivity(intent)
            },
            onRemove = { item ->
                AutoEndContactRepository.removeNumber(item.normalizedNumber)
                Toast.makeText(this, "Removed from automatic call ending", Toast.LENGTH_SHORT).show()
            },
        )
        rvContacts.layoutManager = LinearLayoutManager(this)
        rvContacts.adapter = adapter

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderFiltered()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnAddContact.setOnClickListener { openContactPicker() }
        btnAddNumber.setOnClickListener { openAddUnsavedNumberDialog() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AutoEndContactRepository.contactsFlow.collect { list ->
                    allItems = list
                    renderFiltered()
                }
            }
        }
    }

    private fun renderFiltered() {
        val q = etSearch.text?.toString()?.trim()?.lowercase().orEmpty()
        val filtered = if (q.isEmpty()) {
            allItems
        } else {
            allItems.filter { item ->
                val name = ContactHelper.getCachedContact(item.displayNumber)?.name?.lowercase().orEmpty()
                name.contains(q) || item.displayNumber.lowercase().contains(q) ||
                    item.normalizedNumber.contains(q)
            }
        }
        val count = allItems.size
        tvCount.text = if (count == 1) "1 number selected" else "$count numbers selected"
        adapter.submitList(filtered)
        tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        rvContacts.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun openContactPicker() {
        lifecycleScope.launch {
            val contacts = ContactHelper.getAllContactsAsync(this@AutoEndContactsActivity)
            if (contacts.isEmpty()) {
                Toast.makeText(
                    this@AutoEndContactsActivity,
                    "No contacts available (check Contacts permission)",
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }
            val labels = contacts.map { it.name }.toTypedArray()
            AlertDialog.Builder(this@AutoEndContactsActivity)
                .setTitle("Choose contact")
                .setItems(labels) { _, which ->
                    val chosen = contacts.getOrNull(which) ?: return@setItems
                    val nums = if (chosen.allNumbers.isNotEmpty()) {
                        chosen.allNumbers
                    } else {
                        listOf(ContactHelper.LabeledNumber(chosen.phoneNumber))
                    }
                    if (nums.size == 1) {
                        AutoEndContactRepository.addNumber(nums.first().number, chosen.lookupKey)
                        Toast.makeText(this@AutoEndContactsActivity, "Added ${chosen.name}", Toast.LENGTH_SHORT).show()
                    } else {
                        showMultiNumberPicker(chosen, nums)
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun showMultiNumberPicker(
        contact: ContactHelper.ContactItem,
        numbers: List<ContactHelper.LabeledNumber>,
    ) {
        val labels = numbers.map { "${it.typeLabel()}: ${it.number}" }.toTypedArray()
        val checked = BooleanArray(numbers.size) { idx ->
            AutoEndContactRepository.isNumberEnabled(numbers[idx].number)
        }
        AlertDialog.Builder(this)
            .setTitle("Select numbers for ${contact.name}")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Save") { _, _ ->
                numbers.forEachIndexed { idx, num ->
                    AutoEndContactRepository.setNumberEnabled(num.number, checked[idx], contact.lookupKey)
                }
                Toast.makeText(this, "Updated ${contact.name}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openAddUnsavedNumberDialog() {
        val input = EditText(this).apply {
            hint = "Enter phone number"
            inputType = InputType.TYPE_CLASS_PHONE
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle("Add phone number")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                val raw = input.text.toString().trim()
                if (AutoEndContactRepository.addNumber(raw, null)) {
                    Toast.makeText(this, "Added to automatic call ending", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Enter a valid phone number", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
