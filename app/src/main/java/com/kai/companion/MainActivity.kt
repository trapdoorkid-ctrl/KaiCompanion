package com.kai.companion

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.view.ViewGroup
import android.widget.Space
import android.graphics.Color
import android.view.Gravity
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var keyInput: android.widget.EditText
    private lateinit var statusText: TextView
    private lateinit var primaryBtn: Button
    private lateinit var accessBtn: Button
    private lateinit var stopBtn: Button
    private lateinit var resetBdayBtn: Button
    private var primaryAction: (() -> Unit)? = null
    private var overlaySettingsLaunched = false
    private var waitingForAppSettings = false

    private val micLauncher: androidx.activity.result.ActivityResultLauncher<String> = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            continueSetup(true)
        } else if (!shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO)) {
            showNeeds(
                "Microphone is blocked in Android settings. Tap below, allow Microphone for Kai, then come back.",
                "Open App Settings"
            ) { openAppSettings() }
        } else {
            showNeeds(
                "Microphone permission is needed for voice commands. Tap below to allow it.",
                "Allow Microphone"
            ) { micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
        }
    }

    private val overlayLauncher: androidx.activity.result.ActivityResultLauncher<Intent> = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        continueSetup(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        accessBtn.setOnClickListener {
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        stopBtn.setOnClickListener {
            stopService(Intent(this, KaiOverlayService::class.java))
            renderStopped()
        }
        resetBdayBtn.setOnClickListener {
            MemoryStore(this).resetBirthdayTrigger()
            statusText.text = "Dec 26 trigger reset!"
            stopBtn.visibility = View.GONE
            resetBdayBtn.visibility = View.GONE
        }

        if (KaiOverlayService.isRunning) {
            renderRunning()
        } else {
            window.decorView.post {
                continueSetup(savedInstanceState == null)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForAppSettings) {
            waitingForAppSettings = false
            if (hasMicPermission() && !KaiOverlayService.isRunning) {
                overlaySettingsLaunched = false
                continueSetup(true)
            }
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun saveKey() {
        getSharedPreferences("kai_prefs", MODE_PRIVATE).edit()
            .putString("gemini_key", keyInput.text.toString().trim())
            .apply()
    }

    private fun continueSetup(auto: Boolean) {
        if (KaiOverlayService.isRunning) {
            renderRunning()
            return
        }
        saveKey()

        if (!hasMicPermission()) {
            if (auto) {
                statusText.text = "Step 1 of 2: allow Microphone so Kai can hear you."
                micLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
            } else {
                showNeeds(
                    "Microphone permission is needed for voice commands. Tap below to allow it.",
                    "Allow Microphone"
                ) { micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
            }
            return
        }

        if (!android.provider.Settings.canDrawOverlays(this)) {
            if (auto && !overlaySettingsLaunched) {
                overlaySettingsLaunched = true
                statusText.text = "Step 2 of 2: turn on “Allow display over other apps” for Kai, then press Back."
                openOverlaySettings()
            } else {
                showNeeds(
                    "Kai needs “Display over other apps” to float on your screen. Tap below, turn it on for Kai, then press Back.",
                    "Open Floating App Setting"
                ) { overlaySettingsLaunched = true; openOverlaySettings() }
            }
            return
        }

        val hasKey = keyInput.text.toString().trim().isNotBlank()
        statusText.text = if (hasKey) "Kai is awake!" else "Kai is awake! Basic voice works now; add a Gemini key anytime for smarter replies."
        startForegroundService(Intent(this, KaiOverlayService::class.java))
        Toast.makeText(this, if (hasKey) "Kai is awake!" else "Kai is awake! Tap him to talk.", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun openAppSettings() {
        waitingForAppSettings = true
        try {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
        }
    }

    private fun openOverlaySettings() {
        Toast.makeText(this, "Turn on “Allow display over other apps” for Kai, then press Back.", Toast.LENGTH_LONG).show()
        try {
            overlayLauncher.launch(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            overlayLauncher.launch(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun showNeeds(message: String, buttonLabel: String, action: () -> Unit) {
        statusText.text = message
        primaryBtn.text = buttonLabel
        primaryBtn.visibility = View.VISIBLE
        primaryAction = action
        stopBtn.visibility = View.GONE
        resetBdayBtn.visibility = View.GONE
    }

    private fun renderRunning() {
        statusText.text = "Kai is awake and floating.\nTap Kai to talk, double-tap for zoomies, or drag him anywhere."
        primaryBtn.text = "Save Key"
        primaryBtn.visibility = View.VISIBLE
        primaryAction = {
            saveKey()
            val hasKey = keyInput.text.toString().trim().isNotBlank()
            statusText.text = if (hasKey) "Key saved. Kai will use it on your next command." else "Key cleared. Basic offline commands still work."
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        }
        accessBtn.visibility = View.VISIBLE
        stopBtn.visibility = View.VISIBLE
        resetBdayBtn.visibility = View.VISIBLE
    }

    private fun renderStopped() {
        statusText.text = "Kai is sleeping."
        primaryBtn.text = "Wake Kai"
        primaryBtn.visibility = View.VISIBLE
        primaryAction = { continueSetup(false) }
        accessBtn.visibility = View.VISIBLE
        stopBtn.visibility = View.GONE
        resetBdayBtn.visibility = View.GONE
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(52), dp(24), dp(24))
            setBackgroundColor(Color.rgb(17, 24, 39))
        }

        val title = TextView(this).apply {
            text = "Kai"
            textSize = 36f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Your floating Shiba buddy"
            textSize = 16f
            setTextColor(0xFFE5E7EB.toInt())
            gravity = Gravity.CENTER
        }
        statusText = TextView(this).apply {
            text = "Setting up Kai..."
            textSize = 16f
            setTextColor(0xFFFDE68A.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(10))
        }

        keyInput = android.widget.EditText(this).apply {
            hint = "Gemini API key (optional)"
            setText(getSharedPreferences("kai_prefs", MODE_PRIVATE).getString("gemini_key", ""))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF9CA3AF.toInt())
            gravity = Gravity.CENTER
            setSingleLine(true)
        }
        val keyHelp = TextView(this).apply {
            text = "Basic voice commands work without a key. For smarter replies, get a free key at aistudio.google.com/apikey (tap here)."
            textSize = 13f
            setTextColor(0xFF93C5FD.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(14))
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://aistudio.google.com/apikey")))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "Open aistudio.google.com/apikey in your browser", Toast.LENGTH_LONG).show()
                }
            }
        }

        primaryBtn = Button(this).apply {
            text = "Continue"
            setOnClickListener { primaryAction?.invoke() }
        }
        accessBtn = Button(this).apply {
            text = "Optional: Enable Screen Control"
        }
        stopBtn = Button(this).apply {
            text = "Send Kai to Sleep"
            visibility = View.GONE
        }
        resetBdayBtn = Button(this).apply {
            text = "Reset Dec 26 Trigger"
            visibility = View.GONE
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(statusText)
        root.addView(keyInput, LinearLayout.LayoutParams(-1, -2))
        root.addView(keyHelp, LinearLayout.LayoutParams(-1, -2))
        root.addView(primaryBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        root.addView(accessBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        root.addView(stopBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
                val resetBdayBtn = Button(this).apply {
            text = "Reset Dec 26 Trigger (Testing)"
            setOnClickListener {
                MemoryStore.resetBirthday(this@MainActivity)
                Toast.makeText(this@MainActivity, "Birthday trigger reset!", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(resetBdayBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        root.addView(resetBdayBtn, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        setContentView(root)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
