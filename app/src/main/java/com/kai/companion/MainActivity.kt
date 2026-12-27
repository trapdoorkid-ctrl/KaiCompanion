package com.kai.companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var keyInput: EditText
    private lateinit var statusText: TextView
    private lateinit var primaryBtn: Button
    private lateinit var accessBtn: Button
    private lateinit var stopBtn: Button
    private var primaryAction: (() -> Unit)? = null
    private var accessibilitySkipped = false
    private var overlaySettingsLaunched = false
    private var waitingForAppSettings = false

    private val micLauncher: ActivityResultLauncher<String> = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            continueSetup(true)
        } else if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            showNeeds(
                "Microphone is blocked in Android settings. Tap below, allow Microphone for Kai, then come back.",
                "Open App Settings"
            ) { openAppSettings() }
        } else {
            showNeeds(
                "Microphone permission is needed for voice commands. Tap below to allow it.",
                "Allow Microphone"
            ) { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
        }
    }

    private val overlayLauncher: ActivityResultLauncher<Intent> = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        continueSetup(false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        accessBtn.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        stopBtn.setOnClickListener {
            stopService(Intent(this, KaiOverlayService::class.java))
            renderStopped()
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
        // Returning from Accessibility settings with Full Control just
        // switched on: wake Kai automatically.
        if (!KaiOverlayService.isRunning && hasMicPermission() && Settings.canDrawOverlays(this) &&
            KaiAccessibilityService.instance != null
        ) {
            continueSetup(false)
            return
        }
        if (waitingForAppSettings) {
            waitingForAppSettings = false
            if (hasMicPermission() && !KaiOverlayService.isRunning) {
                overlaySettingsLaunched = false
                continueSetup(true)
            }
        }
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

        keyInput = EditText(this).apply {
            hint = "Gemini API key (optional)"
            setText(getSharedPreferences("kai_prefs", MODE_PRIVATE).getString("gemini_key", ""))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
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
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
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
            text = "Enable Full Device Control (optional)"
        }
        stopBtn = Button(this).apply {
            text = "Send Kai to Sleep"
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
        root.addView(Button(this).apply {
            text = "Reset Dec 26 Trigger"
            setOnClickListener {
                MemoryStore.resetBirthday(this@MainActivity)
                Toast.makeText(this@MainActivity, "Birthday trigger reset!", Toast.LENGTH_SHORT).show()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(20) })
        setContentView(root)
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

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
                statusText.text = "Step 1 of 3: allow Microphone so Kai can hear you."
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                showNeeds(
                    "Microphone permission is needed for voice commands. Tap below to allow it.",
                    "Allow Microphone"
                ) { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }
            }
            return
        }

        if (!Settings.canDrawOverlays(this)) {
            if (auto && !overlaySettingsLaunched) {
                overlaySettingsLaunched = true
                statusText.text = "Step 2 of 3: turn on \"Allow display over other apps\" for Kai, then press Back."
                openOverlaySettings()
            } else {
                showNeeds(
                    "Kai needs \"Display over other apps\" to float on your screen. Tap below, turn it on for Kai, then press Back.",
                    "Open Floating App Setting"
                ) {
                    overlaySettingsLaunched = true
                    openOverlaySettings()
                }
            }
            return
        }

        if (KaiAccessibilityService.instance == null && !accessibilitySkipped) {
            statusText.text = "Step 3 (recommended): switch on Kai in Accessibility settings so he can tap, swipe, scroll and type for you (\"Enable Full Device Control\" below), then press Back. " +
                "Or wake him without it — basic voice commands still work."
            primaryBtn.text = "Wake Kai without Full Control"
            primaryBtn.visibility = View.VISIBLE
            primaryAction = {
                accessibilitySkipped = true
                continueSetup(false)
            }
            accessBtn.visibility = View.VISIBLE
            stopBtn.visibility = View.GONE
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
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun openOverlaySettings() {
        Toast.makeText(this, "Turn on \"Allow display over other apps\" for Kai, then press Back.", Toast.LENGTH_LONG).show()
        try {
            overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            overlayLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
        }
    }

    private fun showNeeds(message: String, buttonLabel: String, action: () -> Unit) {
        statusText.text = message
        primaryBtn.text = buttonLabel
        primaryBtn.visibility = View.VISIBLE
        primaryAction = action
        stopBtn.visibility = View.GONE
    }

    private fun renderRunning() {
        val controlOn = KaiAccessibilityService.instance != null
        statusText.text = "Kai is awake and floating.\n" + if (controlOn) {
            "Full Device Control is ON — ask Kai to tap, type, scroll or open things."
        } else {
            "Full Device Control is OFF — tap below so Kai can tap, type and scroll for you."
        }
        accessBtn.text = if (controlOn) "Full Device Control: ON" else "Enable Full Device Control"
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
    }

    private fun renderStopped() {
        statusText.text = "Kai is sleeping."
        primaryBtn.text = "Wake Kai"
        primaryBtn.visibility = View.VISIBLE
        primaryAction = { continueSetup(false) }
        accessBtn.visibility = View.VISIBLE
        stopBtn.visibility = View.GONE
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
