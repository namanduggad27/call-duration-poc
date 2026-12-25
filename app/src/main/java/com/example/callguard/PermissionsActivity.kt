package com.example.callguard

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Live permissions checklist showing Granted / Denied / Optional status
 * with one-tap Grant or Settings shortcuts.
 */
class PermissionsActivity : AppCompatActivity() {

    private data class PermRow(
        val title: String,
        val description: String,
        val isOptional: Boolean,
        val isGranted: Boolean,
        val onAction: (() -> Unit)?,
    )

    private lateinit var layoutList: LinearLayout

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            renderChecklist()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_permissions)

        findViewById<ImageButton>(R.id.btnPermBack).setOnClickListener { finish() }
        layoutList = findViewById(R.id.layoutPermissionsList)
        findViewById<Button>(R.id.btnOpenAppSettings).setOnClickListener {
            openAppSettings()
        }
    }

    override fun onResume() {
        super.onResume()
        renderChecklist()
    }

    private fun hasPerm(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun renderChecklist() {
        val rows = mutableListOf<PermRow>()

        rows.add(
            PermRow(
                title = "Phone calls",
                description = "Required to place outgoing calls",
                isOptional = false,
                isGranted = hasPerm(Manifest.permission.CALL_PHONE),
                onAction = { permLauncher.launch(Manifest.permission.CALL_PHONE) },
            ),
        )
        rows.add(
            PermRow(
                title = "Phone state & SIM accounts",
                description = "Used to read available calling SIM accounts",
                isOptional = false,
                isGranted = hasPerm(Manifest.permission.READ_PHONE_STATE),
                onAction = { permLauncher.launch(Manifest.permission.READ_PHONE_STATE) },
            ),
        )
        rows.add(
            PermRow(
                title = "Read contacts",
                description = "Caller ID, favourites, and T9 search",
                isOptional = false,
                isGranted = hasPerm(Manifest.permission.READ_CONTACTS),
                onAction = { permLauncher.launch(Manifest.permission.READ_CONTACTS) },
            ),
        )
        rows.add(
            PermRow(
                title = "Edit contacts",
                description = "In-app create, edit, delete & favourite contacts",
                isOptional = true,
                isGranted = hasPerm(Manifest.permission.WRITE_CONTACTS),
                onAction = { permLauncher.launch(Manifest.permission.WRITE_CONTACTS) },
            ),
        )
        rows.add(
            PermRow(
                title = "Call log",
                description = "Syncs system call history when default phone app",
                isOptional = false,
                isGranted = hasPerm(Manifest.permission.READ_CALL_LOG),
                onAction = { permLauncher.launch(Manifest.permission.READ_CALL_LOG) },
            ),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            rows.add(
                PermRow(
                    title = "Notifications",
                    description = "Incoming calls, missed calls, and presence alerts",
                    isOptional = false,
                    isGranted = hasPerm(Manifest.permission.POST_NOTIFICATIONS),
                    onAction = { permLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                ),
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fsiGranted = getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
            rows.add(
                PermRow(
                    title = "Full-screen presence alerts",
                    description = "Shows incoming calls and alerts over lock screen",
                    isOptional = false,
                    isGranted = fsiGranted,
                    onAction = {
                        try {
                            startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.parse("package:$packageName"),
                                ),
                            )
                        } catch (_: Exception) {
                            openAppSettings()
                        }
                    },
                ),
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            rows.add(
                PermRow(
                    title = "Bluetooth devices",
                    description = "Shows Bluetooth headset names during calls",
                    isOptional = true,
                    isGranted = hasPerm(Manifest.permission.BLUETOOTH_CONNECT),
                    onAction = { permLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) },
                ),
            )
        }
        rows.add(
            PermRow(
                title = "Microphone (experimental)",
                description = "Only needed if using call audio recording",
                isOptional = true,
                isGranted = hasPerm(Manifest.permission.RECORD_AUDIO),
                onAction = { permLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            ),
        )

        layoutList.removeAllViews()
        val pad = (14 * resources.displayMetrics.density).toInt()
        val marginB = (10 * resources.displayMetrics.density).toInt()

        for (row in rows) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = marginB }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(this).apply {
                text = if (row.isOptional) "${row.title} (Optional)" else row.title
                setTextColor(ContextCompat.getColor(this@PermissionsActivity, R.color.cg_text_primary))
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val descTv = TextView(this).apply {
                text = row.description
                setTextColor(ContextCompat.getColor(this@PermissionsActivity, R.color.cg_text_secondary))
                textSize = 12f
            }
            val statusTv = TextView(this).apply {
                text = if (row.isGranted) "Granted" else "Not granted"
                setTextColor(
                    ContextCompat.getColor(
                        this@PermissionsActivity,
                        if (row.isGranted) R.color.cg_incoming_call else R.color.cg_missed_call,
                    ),
                )
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            textCol.addView(titleTv)
            textCol.addView(descTv)
            textCol.addView(statusTv)
            card.addView(textCol)

            if (!row.isGranted && row.onAction != null) {
                val btn = Button(this).apply {
                    text = "Allow"
                    isAllCaps = false
                    setBackgroundResource(R.drawable.bg_button_primary)
                    setTextColor(ContextCompat.getColor(this@PermissionsActivity, R.color.cg_on_primary))
                    textSize = 12f
                    stateListAnimator = null
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        (36 * resources.displayMetrics.density).toInt(),
                    ).apply { marginStart = (10 * resources.displayMetrics.density).toInt() }
                    setOnClickListener { row.onAction.invoke() }
                }
                card.addView(btn)
            }
            layoutList.addView(card)
        }
    }

    private fun openAppSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Unable to open system settings", Toast.LENGTH_SHORT).show()
        }
    }
}
