package com.kai.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.KeyguardManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_USER_PRESENT || action == Intent.ACTION_DATE_CHANGED) {
            
            // Auto-start overlay if not running
            if (!KaiOverlayService.isRunning) {
                try {
                    context.startForegroundService(Intent(context, KaiOverlayService::class.java))
                } catch (_: Exception) {}
            }

            // Check Birthday Trigger
            if (MemoryStore.isBirthdayTime() && !MemoryStore.wasBirthdayShown(context)) {
                val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                if (!km.isKeyguardLocked) {
                    val bdayIntent = Intent(context, BirthdayActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    }
                    context.startActivity(bdayIntent)
                }
            }
        }
    }
}
