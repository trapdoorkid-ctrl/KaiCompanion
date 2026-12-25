package com.kai.companion

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class KaiAccessibilityService : AccessibilityService() {

    companion object {
        var instance: KaiAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    fun readVisibleScreenText(): String {
        val root = rootInActiveWindow ?: return "Could not read screen."
        val sb = StringBuilder()
        collectText(root, sb, 0)
        val text = sb.toString().trim()
        return if (text.isEmpty()) "Screen has no readable text." else text.take(2500)
    }

    private fun collectText(node: AccessibilityNodeInfo?, sb: StringBuilder, depth: Int) {
        if (node == null || depth > 14 || sb.length > 2500) return
        node.text?.let {
            val s = it.toString().trim()
            if (s.isNotEmpty()) sb.append(s).append("\n")
        }
        for (i in 0 until node.childCount) {
            collectText(node.getChild(i), sb, depth + 1)
        }
    }

    fun doGlobal(actionName: String): String {
        val code = when (actionName.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "screenshot" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_TAKE_SCREENSHOT else return "Requires Android 9+"
            else -> return "Unknown action"
        }
        performGlobalAction(code)
        return "Executed $actionName"
    }
}