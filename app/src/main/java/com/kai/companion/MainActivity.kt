package com.kai.companion

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("kai_prefs", MODE_PRIVATE)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }

        val keyInput = EditText(this).apply {
            hint = "Paste Gemini API Key"
            setText(prefs.getString("gemini_key", ""))
        }

        val btnMic = Button(this).apply {
            text = "1. Grant Microphone Permission"
            setOnClickListener {
                ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            }
        }

        val btnOverlay = Button(this).apply {
            text = "2. Allow Floating Over Apps"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }

        val btnAccess = Button(this).apply {
            text = "3. Enable Screen Control (Accessibility)"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnStart = Button(this).apply {
            text = "4. Summon Kai"
            setOnClickListener {
                prefs.edit().putString("gemini_key", keyInput.text.toString().trim()).apply()
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    Toast.makeText(this@MainActivity, "Enable Floating Over Apps first", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                startForegroundService(Intent(this@MainActivity, KaiOverlayService::class.java))
                finish()
            }
        }

        val btnStop = Button(this).apply {
            text = "Send Kai to Sleep"
            setOnClickListener {
                stopService(Intent(this@MainActivity, KaiOverlayService::class.java))
            }
        }

        listOf(keyInput, btnMic, btnOverlay, btnAccess, btnStart, btnStop).forEach { layout.addView(it) }
        setContentView(layout)
    }
}