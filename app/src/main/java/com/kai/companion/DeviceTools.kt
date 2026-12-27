package com.kai.companion

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Kai's brain-to-hands wiring.
 *
 * 1. [runLocalCommand] — offline voice commands (no API key, no network).
 * 2. [askGemini] — Gemini 2.5 Flash tool-calling agent loop with the full
 *    device-control toolset (taps, swipes, typing, screenshots it can see).
 *
 * Both paths funnel into [executeTool]. Destructive taps are gated inside
 * [KaiAccessibilityService] by a user confirmation prompt on the overlay.
 */
class DeviceTools(private val context: Context) {

    data class KaiReply(val mood: String, val text: String)

    /** Set after a screenshot tool call; the Gemini loop attaches it as vision input. */
    @Volatile
    var lastScreenshotBase64: String? = null
        private set

    private val accessibilityOff = "Accessibility (Full Device Control) is not turned on yet. " +
        "Open the Kai app and tap \"Enable Full Device Control\", then switch Kai on in Accessibility settings."

    private fun access(): KaiAccessibilityService? = KaiAccessibilityService.instance

    // ------------------------------------------------------------------
    // Argument coercion (Gemini may send strings, ints, bools depending on schema)
    // ------------------------------------------------------------------

    private fun argString(args: JSONObject, key: String, def: String = ""): String {
        if (!args.has(key) || args.isNull(key)) return def
        return when (val v = args.opt(key)) {
            is String -> v
            is Number, is Boolean -> v.toString()
            else -> def
        }
    }

    private fun argInt(args: JSONObject, key: String, def: Int = 0): Int {
        if (!args.has(key) || args.isNull(key)) return def
        return when (val v = args.opt(key)) {
            is Number -> v.toInt()
            is String -> v.trim().toDoubleOrNull()?.toInt() ?: def
            is Boolean -> if (v) 1 else 0
            else -> def
        }
    }

    private fun argBool(args: JSONObject, key: String, def: Boolean = false): Boolean {
        if (!args.has(key) || args.isNull(key)) return def
        return when (val v = args.opt(key)) {
            is Boolean -> v
            is String -> v.trim().equals("true", true) || v.trim() == "1"
            is Number -> v.toInt() != 0
            else -> def
        }
    }

    private fun argFirstString(args: JSONObject, vararg keys: String, def: String = ""): String {
        for (k in keys) {
            val v = argString(args, k, "")
            if (v.isNotBlank()) return v
        }
        return def
    }

    // ------------------------------------------------------------------
    // Offline commands
    // ------------------------------------------------------------------

    fun runLocalCommand(text: String): KaiReply? {
        val q = text.lowercase(Locale.getDefault()).trim().trim('.', '!', '?')
        if (q.isEmpty()) return null

        MemoryStore.checkSpecialPhrase(q)?.let { return it }

        if (Regex("\\b(hello|hi|hey|hiya|good morning|good afternoon|good evening|how are you|who are you|what's your name|good boy|good dog)\\b").containsMatchIn(q)) {
            return KaiReply("happy_greeting", "Woof! I'm Kai, your Shiba buddy. I can open apps, tap and type on screen, read your screen, set timers — just ask.")
        }
        if (Regex("\\b(goodbye|bye|see you|quiet|stop talking|be quiet)\\b").containsMatchIn(q)) {
            return KaiReply("idle", "Okay, I'll be right here.")
        }

        // Pure behaviour moods (Kai acts them out, no tool needed)
        when (q) {
            "zoomies", "do zoomies" -> return KaiReply("zoomies", "ZOOMIES!")
            "bark", "bark for me" -> return KaiReply("bark", "Woof!")
            "sit", "sit down", "sit pretty" -> return KaiReply("sit", "Sitting pretty.")
            "stretch", "big stretch" -> return KaiReply("stretch", "Big stretch!")
            "shake", "shake off", "shake it off" -> return KaiReply("shake", "Shaking off!")
        }

        if (q.contains("flashlight") || q.contains("torch")) {
            val off = Regex("\\b(off|disable|stop|kill)\\b").containsMatchIn(q)
            return local("toggle_flashlight", JSONObject().put("enabled", !off), if (off) "idle" else "tippy_taps")
        }

        Regex("\\b(\\d+)\\s*(second|seconds|sec|secs|minute|minutes|min|mins)\\s*(timer|countdown)\\b").find(q)?.let { m ->
            return setLocalTimer(m.groupValues[1].toIntOrNull() ?: 1, m.groupValues[2])
        }
        Regex("\\b(?:timer|countdown)\\s*(?:for|of)?\\s*(\\d+)\\s*(second|seconds|sec|secs|minute|minutes|min|mins)\\b").find(q)?.let { m ->
            return setLocalTimer(m.groupValues[1].toIntOrNull() ?: 1, m.groupValues[2])
        }

        Regex("\\balarm\\s*(?:for|at)?\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\b").find(q)?.let { m ->
            var hour = m.groupValues[1].toIntOrNull() ?: 7
            val minute = m.groupValues[2].toIntOrNull() ?: 0
            val half = m.groupValues[3]
            if (half == "pm" && hour < 12) hour += 12
            if (half == "am" && hour == 12) hour = 0
            if (hour in 0..23 && minute in 0..59) {
                return local("set_alarm", JSONObject().put("hour", hour).put("minute", minute).put("label", "Kai Alarm"), "tippy_taps")
            }
        }

        if (Regex("\\b(next (song|track)|skip (song|track))\\b").containsMatchIn(q)) {
            return local("media_control", JSONObject().put("action", "next"), "tippy_taps")
        }
        if (Regex("\\b(previous|last) (song|track)\\b").containsMatchIn(q)) {
            return local("media_control", JSONObject().put("action", "previous"), "tippy_taps")
        }
        if (Regex("\\b(play|pause|resume|stop)\\s+(music|song|audio|playback)\\b").containsMatchIn(q)) {
            return local("media_control", JSONObject().put("action", "play_pause"), "happy_greeting")
        }
        if (Regex("\\bvolume up\\b|\\bturn (it |the volume )?up\\b").containsMatchIn(q) && q.contains("volume") || q == "volume up") {
            return local("set_volume", JSONObject().put("action", "up"), "tippy_taps")
        }
        if (q.contains("volume") && Regex("\\b(down|lower|quieter)\\b").containsMatchIn(q)) {
            return local("set_volume", JSONObject().put("action", "down"), "tippy_taps")
        }
        if (Regex("\\b(mute|silence)\\b").containsMatchIn(q) && !q.contains("quiet")) {
            return local("set_volume", JSONObject().put("action", "mute"), "idle")
        }
        Regex("\\bvolume\\s*(?:to|at)?\\s*(\\d{1,3})\\b|\\bset volume to (\\d{1,3})\\b").find(q)?.let { m ->
            val pct = (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull() ?: return@let
            return local("set_volume", JSONObject().put("action", "set").put("percent", pct.coerceIn(0, 100)), "tippy_taps")
        }

        Regex("^wait\\s+(?:for\\s+)?(\\d{1,2})\\s*seconds?\\b").find(q)?.let { m ->
            return local("device_wait", JSONObject().put("seconds", m.groupValues[1].toIntOrNull() ?: 1), "idle")
        }

        if (Regex("\\b(battery|charge)\\b").containsMatchIn(q) && Regex("\\b(how much|level|percentage|percent|left|status|%)\\b").containsMatchIn(q)) {
            return local("get_battery", JSONObject(), "head_tilt")
        }
        if (Regex("\\b(notifications?|alerts?)\\b").containsMatchIn(q) && Regex("\\b(read|show|what|any|check|list)\\b").containsMatchIn(q)) {
            return local("read_notifications", JSONObject(), "head_tilt")
        }
        if (Regex("\\b(take (a )?screenshot|screenshot|picture of (the|my) screen|capture (the|my) screen)\\b").containsMatchIn(q)) {
            return local("screenshot", JSONObject(), "tippy_taps")
        }
        if (Regex("\\b(read (my |the )?screen|what('s| is) on (my |the )?screen)\\b").containsMatchIn(q)) {
            return local("read_screen", JSONObject(), "head_tilt")
        }
        if (Regex("\\b(go home|home screen|press home)\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "home"), "walk")
        }
        if (Regex("\\b(go back|press back)\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "back"), "walk")
        }
        if (Regex("\\b(recent apps|show recents|recent tasks)\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "recents"), "walk")
        }
        if (Regex("\\b(open|show) notifications\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "notifications"), "tippy_taps")
        }
        if (Regex("\\b(quick settings|control center|control centre)\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "quick_settings"), "tippy_taps")
        }
        if (Regex("\\b(lock (the )?(screen|phone)|lock it)\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "lock_screen"), "idle")
        }
        if (Regex("\\b(split screen|split-screen)\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "split_screen"), "walk")
        }
        if (Regex("\\b(press|hit|tap)\\s+enter\\b").containsMatchIn(q)) {
            return local("press_enter", JSONObject(), "tippy_taps")
        }
        if (Regex("\\bpinch\\s+out\\b|\\bzoom in\\b").containsMatchIn(q)) {
            return local("pinch_zoom", JSONObject().put("zoom_in", true), "tippy_taps")
        }
        if (Regex("\\bpinch\\s+in\\b|\\bzoom out\\b").containsMatchIn(q)) {
            return local("pinch_zoom", JSONObject().put("zoom_in", false), "tippy_taps")
        }

        // Typing / clipboard
        Regex("^(?:type|write)\\s+(.+?)\\s+(?:into|in) (?:the )?(?:field|box|search)\\b").find(q)?.let { m ->
            // Keep original casing from the spoken text where possible.
            val typed = Regex("^(?:type|write)\\s+(.+?)\\s+(?:into|in) ", RegexOption.IGNORE_CASE)
                .find(text.trim())?.groupValues?.get(1)?.trim() ?: m.groupValues[1]
            return local("type_text", JSONObject().put("text", typed), "tippy_taps")
        }
        Regex("^(?:type|write)\\s+(?:saying\\s+)?(.+)$").find(q)?.let { m ->
            val typed = Regex("^(?:type|write)\\s+(?:saying\\s+)?", RegexOption.IGNORE_CASE)
                .replace(text.trim(), "").trim() ?: m.groupValues[1]
            return local("type_text", JSONObject().put("text", typed), "tippy_taps")
        }
        if (Regex("\\bclear (the )?(text|field|box|input)\\b").containsMatchIn(q)) {
            return local("clear_field", JSONObject(), "tippy_taps")
        }
        Regex("^copy\\s+(.+)$").find(q)?.let { m ->
            val copied = Regex("^copy\\s+", RegexOption.IGNORE_CASE).replace(text.trim(), "").trim()
            val valid = copied.ifBlank { m.groupValues[1] }
            return local("copy_text", JSONObject().put("text", valid), "tippy_taps")
        }
        if (Regex("^paste\\b").containsMatchIn(q)) {
            return local("paste_text", JSONObject(), "tippy_taps")
        }

        // Scroll / swipe
        Regex("\\bscroll\\s+(up|down|left|right)(?:\\s+(\\d+))?\\b").find(q)?.let { m ->
            return local("scroll_screen", JSONObject().put("direction", m.groupValues[1]).put("pages", m.groupValues[2].toIntOrNull() ?: 1), "walk")
        }
        Regex("\\bswipe\\s+(up|down|left|right)\\b").find(q)?.let { m ->
            return local("scroll_screen", JSONObject().put("direction", m.groupValues[1]), "walk")
        }

        // Settings panels (Android blocks direct wifi/bluetooth toggles for apps)
        Regex("\\b(turn|switch)\\s+(on|off)\\s+(wifi|wi-fi|bluetooth)\\b").find(q)?.let { m ->
            val result = safeExecute("open_settings", JSONObject().put("section", m.groupValues[3]))
            return KaiReply("head_tilt", "$result Tap the switch there — Android makes you flip Wi-Fi/Bluetooth yourself.")
        }
        Regex("^(?:open|go to|show)?\\s*(wifi|wi-fi|bluetooth|location|display|brightness|sound|apps?|accessibility|notifications?|battery|settings?)\\s+settings\\b").find(q)?.let { m ->
            return local("open_settings", JSONObject().put("section", m.groupValues[1]), "walk")
        }
        if (q == "open settings" || q == "settings") {
            return local("open_settings", JSONObject().put("section", "general"), "walk")
        }

        // URLs before generic "open <app>"
        Regex("^(?:open|go to|visit|launch)\\s+(https?://\\S+|[\\w-]+\\.(?:com|org|net|io|ai|co|dev|app|me|tv|gg)(?:/\\S*)?)\\s*$").find(q)?.let { m ->
            return local("open_url", JSONObject().put("url", m.groupValues[1]), "walk")
        }
        Regex("^(?:call|dial)\\s+([+\\d][\\d\\s\\-\\(\\)]{2,})$").find(q)?.let { m ->
            return local("dial_number", JSONObject().put("number", m.groupValues[1].trim()), "tippy_taps")
        }
        Regex("^search\\s+(?:for\\s+|web for\\s+)?(.+)$").find(q)?.let { m ->
            return local("web_search", JSONObject().put("query", m.groupValues[1].trim()), "walk")
        }
        Regex("^share\\s+(.+)$").find(q)?.let { m ->
            val shared = Regex("^share\\s+", RegexOption.IGNORE_CASE).replace(text.trim(), "").trim()
            return local("share_text", JSONObject().put("text", shared.ifBlank { m.groupValues[1] }), "tippy_taps")
        }

        // Tap / long-press an on-screen label. "long press" first.
        Regex("^(?:long press|press and hold)\\s+(?:on\\s+|the\\s+)?(.+)$").find(q)?.let { m ->
            return local("tap_text", JSONObject().put("text", m.groupValues[1].trim()).put("long_press", true), "tippy_taps")
        }
        Regex("^(?:tap|click|press|hit|push)\\s+(?:on\\s+|the\\s+)?(.+)$").find(q)?.let { m ->
            val target = m.groupValues[1].trim()
            // "press home/back/enter" etc. were handled above; still guard:
            if (target in setOf("home", "back", "enter")) {
                return local("system_nav", JSONObject().put("action", target), "walk")
            }
            return local("tap_text", JSONObject().put("text", target), "tippy_taps")
        }

        Regex("^(?:open|launch|start)\\s+(.+)$").find(q)?.let { m ->
            val appName = m.groupValues[1].replace(Regex("\\b(the|app)\\b"), "").trim()
            if (appName.isNotEmpty()) {
                val r = safeExecute("open_app", JSONObject().put("app_name", appName))
                return KaiReply(if (r.startsWith("Opened")) "walk" else "head_tilt", r)
            }
        }
        return null
    }

    private fun setLocalTimer(amount: Int, unit: String): KaiReply {
        val seconds = if (unit.startsWith("min")) amount * 60 else amount
        return local("set_timer", JSONObject().put("seconds", seconds).put("label", "Kai Timer"), "tippy_taps")
    }

    private fun local(tool: String, args: JSONObject, mood: String): KaiReply {
        val result = safeExecute(tool, args)
        val failedPrefixes = listOf(
            "Could not", "No ", "Accessibility", "Unknown", "Requires", "Cannot",
            "Cancelled", "Point (", "No text field", "No focused", "No editable"
        )
        val failed = failedPrefixes.any { result.startsWith(it) }
        return KaiReply(if (failed) "head_tilt" else mood, result)
    }

    private fun safeExecute(tool: String, args: JSONObject): String = try {
        executeTool(tool, args)
    } catch (e: Exception) {
        "Could not do that: ${e.message ?: e.javaClass.simpleName}"
    }

    // ------------------------------------------------------------------
    // Gemini agent loop
    // ------------------------------------------------------------------

    private data class FnParam(val name: String, val type: String, val desc: String, val required: Boolean = true)

    private fun fn(name: String, desc: String, vararg params: FnParam): JSONObject {
        val properties = JSONObject()
        val required = JSONArray()
        for (p in params) {
            properties.put(p.name, JSONObject().put("type", p.type).put("description", p.desc))
            if (p.required) required.put(p.name)
        }
        val parameters = JSONObject().put("type", "OBJECT").put("properties", properties)
        if (required.length() > 0) parameters.put("required", required)
        return JSONObject().put("name", name).put("description", desc).put("parameters", parameters)
    }

    private fun p(name: String, type: String, desc: String, required: Boolean = true) =
        FnParam(name, type, desc, required)

    fun askGemini(apiKey: String, userMessage: String): KaiReply {
        val systemPrompt = """
You are Kai, a loyal, affectionate Shiba Inu AI assistant living as a floating avatar on the user's Android phone. You have FULL device control through your tools: you can open apps, read the visible screen, tap anything by its label or by pixel coordinates, long-press, swipe, drag, pinch-zoom, scroll, type into text fields, copy/paste, press Enter, use Home/Back/Recents/Notifications/Quick Settings/lock screen, take screenshots (you can SEE screenshots you take), read notifications, control volume/media/flashlight, set timers/alarms, open websites and settings panels, and share text.

How to act, step by step like an agent:
1. Before tapping something you have not seen, call read_screen to see the current app, labels and pixel coordinates.
2. Prefer tap_text with the exact visible label. Use tap_at with the center pixel coordinates from read_screen when no label matches.
3. After each action, verify with read_screen (or screenshot when layout matters) before deciding the next step.
4. Chain tools across your turns until the user's request is fully done (e.g. open app -> wait -> read -> tap -> type -> press_enter -> read to confirm).
5. If something is not found, read the screen again and adapt; never invent labels or coordinates.
6. Destructive buttons (Delete, Pay, Uninstall, Send money...) trigger an automatic confirmation prompt on the phone. If the result says Cancelled, the user said no: stop and tell them.
7. Never type passwords or payment details. Secure banking/password screens may be invisible to you; say so if read_screen is empty.
8. Android blocks apps from toggling Wi-Fi/Bluetooth directly, sending SMS silently, or confirming payment screens. Open the relevant panel/composer instead and tell the user what to tap.

ALWAYS start your final answer with exactly one mood tag:
[mood:happy_greeting], [mood:tippy_taps], [mood:zoomies], [mood:bark], [mood:walk], [mood:sit], [mood:nap], [mood:stretch], [mood:shake], [mood:sniff_ground], [mood:head_tilt], or [mood:idle].
Keep final replies short and warm (1-2 sentences). While you are still working through tool calls, don't write a final answer yet.
""".trimIndent()

        val declarations = JSONArray().apply {
            put(fn("open_app", "Open an installed app by name", p("app_name", "STRING", "App name, e.g. Spotify, Chrome, WhatsApp")))
            put(fn("list_apps", "List installed launchable apps, optionally filtered by text", p("query", "STRING", "Filter text (optional)", false)))
            put(fn("open_url", "Open a website URL in the browser", p("url", "STRING", "Full URL, e.g. https://www.google.com")))
            put(fn("web_search", "Search the web", p("query", "STRING", "Search query")))
            put(fn("set_timer", "Set a countdown timer", p("seconds", "INTEGER", "Total seconds", false), p("minutes", "INTEGER", "Minutes (used if seconds absent)", false), p("label", "STRING", "Label", false)))
            put(fn("set_alarm", "Set an alarm", p("hour", "INTEGER", "Hour 0-23"), p("minute", "INTEGER", "Minute 0-59"), p("label", "STRING", "Label", false)))
            put(fn("toggle_flashlight", "Turn flashlight on or off", p("enabled", "BOOLEAN", "true to turn on, false to turn off")))
            put(fn("media_control", "Control music playback", p("action", "STRING", "play_pause, next, previous or stop")))
            put(fn("set_volume", "Control media volume", p("action", "STRING", "set, up, down, mute or unmute", false), p("percent", "INTEGER", "Volume percent 0-100 when action=set", false)))
            put(fn("read_screen", "Read the visible screen: current app, every visible label/id with pixel bounds and center coordinates, and states (clickable/scrollable/editable/focused). Call this before tapping."))
            put(fn("screenshot", "Take a screenshot. The image is shown to you next so you can see the screen. Also saved to Pictures/Kai."))
            put(fn("tap_text", "Tap the visible element whose text/content-description/id matches. Best way to tap buttons. Destructive labels ask the user to confirm first.", p("text", "STRING", "Exact visible label or part of it"), p("long_press", "BOOLEAN", "Long-press instead (optional)", false)))
            put(fn("tap_at", "Tap or long-press an exact pixel point. Use center coordinates from read_screen.", p("x", "INTEGER", "Pixel x"), p("y", "INTEGER", "Pixel y"), p("long_press", "BOOLEAN", "Long-press instead (optional)", false)))
            put(fn("swipe", "Swipe between two pixel points", p("x1", "INTEGER", ""), p("y1", "INTEGER", ""), p("x2", "INTEGER", ""), p("y2", "INTEGER", ""), p("duration_ms", "INTEGER", "Swipe duration, default 350, optional", false)))
            put(fn("drag", "Drag (slow swipe, e.g. moving a slider or icon) between two pixel points", p("x1", "INTEGER", ""), p("y1", "INTEGER", ""), p("x2", "INTEGER", ""), p("y2", "INTEGER", ""), p("duration_ms", "INTEGER", "Drag duration, default 700, optional", false)))
            put(fn("pinch_zoom", "Pinch out to zoom in or pinch in to zoom out at screen center", p("zoom_in", "BOOLEAN", "true = zoom in")))
            put(fn("scroll_screen", "Scroll the current screen (real scroll action on the scrollable area, swipe fallback)", p("direction", "STRING", "up, down, left or right"), p("pages", "INTEGER", "How many times (optional)", false)))
            put(fn("type_text", "Type text into the focused (or first visible) text field. Replaces content unless append=true.", p("text", "STRING", "Text to type"), p("append", "BOOLEAN", "Append instead of replace (optional)", false)))
            put(fn("clear_field", "Clear the focused text field"))
            put(fn("press_enter", "Press Enter/confirm in the focused text field"))
            put(fn("copy_text", "Copy text to the clipboard", p("text", "STRING", "Text to copy")))
            put(fn("paste_text", "Paste the clipboard into the focused text field"))
            put(fn("system_nav", "System navigation", p("action", "STRING", "home, back, recents, notifications, quick_settings, power_dialog, split_screen, lock_screen or screenshot")))
            put(fn("open_settings", "Open an Android settings panel/screen", p("section", "STRING", "general, wifi, bluetooth, location, display, sound, apps, accessibility, battery or notifications")))
            put(fn("dial_number", "Open the dialer with a number pre-filled (user presses call)", p("number", "STRING", "Phone number")))
            put(fn("send_sms", "Open the SMS composer pre-filled (user presses send; Android forbids silent SMS)", p("phone_or_number", "STRING", "Phone number"), p("message", "STRING", "Message text")))
            put(fn("share_text", "Open the Android share sheet with text", p("text", "STRING", "Text to share")))
            put(fn("read_notifications", "Read notifications received since Kai started"))
            put(fn("get_battery", "Get battery level and charging state"))
            put(fn("device_info", "Get battery, device model, Android version, current app and screen size"))
            put(fn("device_wait", "Wait silently before the next step (e.g. for an app to load)", p("seconds", "INTEGER", "Seconds, max 30")))
        }
        val tools = JSONArray().put(JSONObject().put("functionDeclarations", declarations))

        val contents = JSONArray().put(
            JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
        )

        var didAct = false
        repeat(7) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                .put("tools", tools)
                .put("contents", contents)

            val resp = try {
                postGemini(apiKey, body)
            } catch (e: Exception) {
                return if (didAct) KaiReply("happy_greeting", "Done! (I lost my connection to Gemini mid-task, but the steps above went through.)")
                else KaiReply("head_tilt", "I couldn't reach Gemini. Check the internet connection and API key.")
            }
            val candidate = resp.optJSONArray("candidates")?.optJSONObject(0)
                ?: return if (didAct) KaiReply("happy_greeting", "Done!")
                else KaiReply("head_tilt", "Could not reach Gemini right now.")

            val content = candidate.getJSONObject("content")
            contents.put(content)

            val parts = content.getJSONArray("parts")
            val fnCalls = mutableListOf<Pair<String, JSONObject>>()
            val textSb = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.has("functionCall")) {
                    val call = part.getJSONObject("functionCall")
                    fnCalls.add(call.getString("name") to (call.optJSONObject("args") ?: JSONObject()))
                }
                if (part.has("text")) textSb.append(part.getString("text"))
            }

            if (fnCalls.isEmpty()) {
                val raw = textSb.toString().trim()
                val regex = Regex("^\\[mood:([a-z_]+)]\\s*", RegexOption.IGNORE_CASE)
                val match = regex.find(raw)
                val mood = match?.groupValues?.get(1) ?: "happy_greeting"
                val clean = raw.replace(regex, "")
                return KaiReply(mood, clean.ifBlank { "Done!" })
            }

            // Execute every requested tool call in order, then report all results back.
            val responseParts = JSONArray()
            for ((fnName, fnArgs) in fnCalls) {
                val result = safeExecute(fnName, fnArgs)
                if (!result.startsWith("Accessibility (Full Device Control) is not turned on")) didAct = true
                responseParts.put(
                    JSONObject().put(
                        "functionResponse", JSONObject()
                            .put("name", fnName)
                            .put("response", JSONObject().put("result", result.take(6500)))
                    )
                )
                // Attach the screenshot so the model can actually see the screen.
                val shot = lastScreenshotBase64
                if (fnName == "screenshot" && shot != null) {
                    lastScreenshotBase64 = null
                    responseParts.put(
                        JSONObject().put(
                            "inlineData", JSONObject()
                                .put("mimeType", "image/jpeg")
                                .put("data", shot)
                        )
                    )
                    responseParts.put(JSONObject().put("text", "The image above is the current screenshot. Use it to decide the next step, then verify with read_screen if needed."))
                }
            }
            contents.put(JSONObject().put("role", "user").put("parts", responseParts))
        }
        return KaiReply("happy_greeting", if (didAct) "Done!" else "Woof!")
    }

    private fun postGemini(apiKey: String, payload: JSONObject): JSONObject {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            connectTimeout = 15000
            readTimeout = 30000
        }
        conn.outputStream.use { it.write(payload.toString().toByteArray()) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return JSONObject(stream.bufferedReader().readText())
    }

    // ------------------------------------------------------------------
    // Tool execution
    // ------------------------------------------------------------------

    private fun executeTool(name: String, args: JSONObject): String {
        return when (name) {
            "open_app" -> openAppByName(argFirstString(args, "app_name", "name", "app"))
            "list_apps" -> listApps(argString(args, "query"))
            "open_url" -> openUrl(argFirstString(args, "url", "link"))
            "web_search" -> webSearch(argFirstString(args, "query", "text"))
            "set_timer" -> {
                val explicitSeconds = argInt(args, "seconds", -1)
                val seconds = if (explicitSeconds > 0) explicitSeconds
                else argInt(args, "minutes", 1).coerceAtLeast(1) * 60
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(AlarmClock.EXTRA_MESSAGE, argString(args, "label", "Kai Timer"))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                val label = if (seconds >= 60 && seconds % 60 == 0) "${seconds / 60} minute(s)" else "$seconds second(s)"
                "Timer set for $label."
            }
            "set_alarm" -> {
                val h = argInt(args, "hour", 8).coerceIn(0, 23)
                val m = argInt(args, "minute", 0).coerceIn(0, 59)
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, h)
                    putExtra(AlarmClock.EXTRA_MINUTES, m)
                    putExtra(AlarmClock.EXTRA_MESSAGE, argString(args, "label", "Kai Alarm"))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Alarm set for $h:$m."
            }
            "toggle_flashlight" -> {
                val on = argBool(args, "enabled", true)
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val camId = cm.cameraIdList.firstOrNull { id ->
                    cm.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: cm.cameraIdList.firstOrNull()
                ?: return "No flashlight found"
                cm.setTorchMode(camId, on)
                if (on) "Flashlight turned on" else "Flashlight turned off"
            }
            "media_control" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val keyCode = when (argString(args, "action").lowercase()) {
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
                    "fast_forward" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                    "rewind" -> KeyEvent.KEYCODE_MEDIA_REWIND
                    else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                }
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                "Media command sent"
            }
            "set_volume" -> setVolume(args)
            "read_screen" -> access()?.structuredScreen() ?: accessibilityOff
            "screenshot" -> {
                val svc = access() ?: return accessibilityOff
                val summary = svc.captureScreenshotSummary()
                lastScreenshotBase64 = svc.captureScreenshotBase64()
                summary
            }
            "tap_text" -> access()?.tapText(
                argFirstString(args, "text", "query", "label"),
                argBool(args, "long_press", false)
            ) ?: accessibilityOff
            "tap_at" -> {
                val svc = access() ?: return accessibilityOff
                var x = argInt(args, "x")
                var y = argInt(args, "y")
                if (argString(args, "coord_system").contains("1000") || argBool(args, "normalized", false)) {
                    val (w, h) = svc.screenPx()
                    x = (x.coerceIn(0, 1000) * w / 1000)
                    y = (y.coerceIn(0, 1000) * h / 1000)
                }
                if (argBool(args, "long_press", false)) svc.longPressAt(x, y)
                else svc.tapAt(x, y)
            }
            "swipe" -> access()?.swipeCoords(
                argInt(args, "x1"), argInt(args, "y1"), argInt(args, "x2"), argInt(args, "y2"),
                argInt(args, "duration_ms", 350).toLong(), drag = false
            ) ?: accessibilityOff
            "drag" -> access()?.swipeCoords(
                argInt(args, "x1"), argInt(args, "y1"), argInt(args, "x2"), argInt(args, "y2"),
                argInt(args, "duration_ms", 700).toLong(), drag = true
            ) ?: accessibilityOff
            "pinch_zoom" -> access()?.pinchZoom(argBool(args, "zoom_in", true)) ?: accessibilityOff
            "scroll_screen" -> access()?.scrollScreen(
                argFirstString(args, "direction", "dir", def = "down"),
                argInt(args, "pages", 1)
            ) ?: accessibilityOff
            "type_text" -> access()?.typeText(
                argFirstString(args, "text", "value"),
                argBool(args, "append", false)
            ) ?: accessibilityOff
            "clear_field" -> access()?.typeText("", append = false) ?: accessibilityOff
            "press_enter" -> access()?.pressImeEnter() ?: accessibilityOff
            "copy_text" -> access()?.setClipboard(argFirstString(args, "text", "value")) ?: accessibilityOff
            "paste_text" -> {
                val svc = access() ?: return accessibilityOff
                val clip = svc.getClipboard()
                if (clip == "Clipboard is empty") return "Clipboard is empty — copy something first (\"copy ...\")"
                svc.typeText(clip, append = false)
            }
            "system_nav" -> access()?.doGlobal(argString(args, "action")) ?: accessibilityOff
            "read_notifications" -> access()?.readNotificationsText() ?: accessibilityOff
            "get_battery" -> batterySummary()
            "device_info" -> deviceInfo()
            "device_wait" -> {
                val secs = argInt(args, "seconds", 1).coerceIn(0, 30)
                try {
                    Thread.sleep(secs * 1000L)
                } catch (_: InterruptedException) {
                }
                "Waited $secs second(s)"
            }
            "open_settings" -> openSettings(argFirstString(args, "section", "action", def = "general"))
            "dial_number" -> {
                val number = argFirstString(args, "number", "phone").trim()
                if (number.isEmpty()) return "No number given"
                val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Opened dialer for $number — press call to ring"
            }
            "send_sms" -> {
                val intent = Intent(
                    Intent.ACTION_SENDTO,
                    Uri.parse("smsto:${argFirstString(args, "phone_or_number", "number", "to")}")
                ).apply {
                    putExtra("sms_body", argFirstString(args, "message", "text", "body"))
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Opened SMS composer with the message ready — press Send to actually send it"
            }
            "share_text" -> {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, argFirstString(args, "text", "message"))
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(intent, "Share via").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                "Opened the share sheet"
            }
            else -> "Unknown tool"
        }
    }

    private fun setVolume(args: JSONObject): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val action = argFirstString(args, "action", "mode", def = "set").lowercase()
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return when (action) {
            "up" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "Volume up (${volumePercent(am, max)}%)"
            }
            "down" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "Volume down (${volumePercent(am, max)}%)"
            }
            "mute" -> {
                @Suppress("DEPRECATION")
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Muted"
            }
            "unmute" -> {
                @Suppress("DEPRECATION")
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                "Unmuted (${volumePercent(am, max)}%)"
            }
            else -> {
                val pct = argInt(args, "percent", 50).coerceIn(0, 100)
                val level = (max * pct / 100.0).roundToInt()
                am.setStreamVolume(AudioManager.STREAM_MUSIC, level, AudioManager.FLAG_SHOW_UI)
                "Volume set to $pct%"
            }
        }
    }

    private fun volumePercent(am: AudioManager, max: Int): Int {
        if (max <= 0) return 0
        return (am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max).coerceIn(0, 100)
    }

    private fun batterySummary(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val sticky = context.registerReceiver(null, IntentFilterBattery())
        var charging = ""
        if (sticky != null) {
            val status = sticky.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val plugged = sticky.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0)
            charging = when {
                status == android.os.BatteryManager.BATTERY_STATUS_CHARGING -> " and charging"
                status == android.os.BatteryManager.BATTERY_STATUS_FULL -> " (full)"
                plugged != 0 -> " and plugged in"
                else -> ""
            }
        }
        return if (pct < 0) "Battery level unavailable$charging" else "Battery is $pct%$charging"
    }

    private fun IntentFilterBattery() = android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)

    private fun deviceInfo(): String {
        val svc = access()
        val (w, h) = context.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        val sb = StringBuilder()
        sb.append(batterySummary()).append(". ")
        sb.append("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}). ")
        sb.append("Screen: ${w}x$h. ")
        sb.append("Current app: ${svc?.currentAppLabel() ?: accessibilityOff}")
        return sb.toString()
    }

    private fun openSettings(sectionRaw: String): String {
        val section = sectionRaw.lowercase().trim()
        val panelOrLegacy: List<Intent> = when {
            section.contains("wifi") || section.contains("wi-fi") -> listOf(
                panelIntent(Settings.Panel.ACTION_WIFI),
                Intent(Settings.ACTION_WIFI_SETTINGS)
            )
            section.contains("bluetooth") -> listOf(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            )
            section.contains("location") -> listOf(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            section.contains("display") || section.contains("brightness") -> listOf(Intent(Settings.ACTION_DISPLAY_SETTINGS))
            section.contains("sound") || section.contains("volume") -> listOf(Intent(Settings.ACTION_SOUND_SETTINGS))
            section.contains("accessibility") -> listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            section.contains("batter") -> listOf(
                Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS),
                Intent("android.settings.POWER_USAGE_SUMMARY")
            )
            section.contains("notif") -> listOf(Intent(Settings.ACTION_SETTINGS))
            section.contains("app") -> listOf(Intent(Settings.ACTION_APPLICATION_SETTINGS))
            else -> listOf(Intent(Settings.ACTION_SETTINGS))
        }
        for (intent in panelOrLegacy) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return "Opened ${section.ifBlank { "settings" }} settings"
            } catch (_: Exception) {
                // Try the next fallback intent.
            }
        }
        return "Could not open settings"
    }

    private fun panelIntent(action: String): Intent {
        val intent = Intent(action)
        if (Build.VERSION.SDK_INT < 29) {
            // Panel intents do not exist before Android 10; force a failure so the fallback runs.
            intent.action = "com.kai.companion.NO_PANEL_$action"
        }
        return intent
    }

    private fun openUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "No URL given"
        val url = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
        return try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            )
            "Opened $url"
        } catch (e: Exception) {
            "Could not open $url: ${e.message ?: "no browser found"}"
        }
    }

    private fun webSearch(query: String): String {
        if (query.isBlank()) return "No search query given"
        try {
            val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return "Searching the web for $query"
        } catch (_: Exception) {
            return openUrl("https://www.google.com/search?q=${URLEncoder.encode(query, "UTF-8")}")
        }
    }

    private fun listApps(query: String): String {
        val pm = context.packageManager
        val matches = launcherApps()
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { query.isBlank() || it.first.contains(query, true) || it.second.contains(query, true) }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
            .take(60)
        if (matches.isEmpty()) return "No installed apps match \"$query\""
        return "Installed apps:\n" + matches.joinToString("\n") { "${it.first} (${it.second})" }
    }

    private fun launcherApps() =
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            PackageManager.MATCH_ALL
        )

    private fun openAppByName(queryRaw: String): String {
        val query = queryRaw.trim()
        if (query.isEmpty()) return "No app name given"
        val pm = context.packageManager

        // Direct package-name launch when the query looks like one.
        try {
            val launch = pm.getLaunchIntentForPackage(query)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                return "Opened $query"
            }
        } catch (_: Exception) {
        }

        fun score(label: String, pkg: String): Int {
            val l = label.lowercase()
            val q = query.lowercase()
            return when {
                l == q -> 100
                l.startsWith(q) -> 80
                l.contains(q) -> 60
                pkg.lowercase() == q -> 70
                pkg.lowercase().contains(q) -> 30
                else -> 0
            }
        }

        val candidates = launcherApps()
            .map { info ->
                val label = info.loadLabel(pm).toString()
                Triple(label, info.activityInfo.packageName, score(label, info.activityInfo.packageName))
            }
            .filter { it.third > 0 }
            .sortedByDescending { it.third }

        val best = candidates.firstOrNull() ?: return "Could not find an app matching \"$query\". Try list_apps."
        val launch = pm.getLaunchIntentForPackage(best.second)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return "Cannot launch ${best.first}"
        context.startActivity(launch)
        return "Opened ${best.first}"
    }
}
