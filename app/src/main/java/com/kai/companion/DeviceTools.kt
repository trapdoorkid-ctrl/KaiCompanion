package com.kai.companion

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.provider.AlarmClock
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

class DeviceTools(private val context: Context) {

    data class KaiReply(val mood: String, val text: String)

    /**
     * Works offline (no Gemini key): common commands are matched locally so Kai can
     * open apps, set timers/alarms, toggle the flashlight, control music and navigate.
     * Returns null when the request needs Gemini's understanding.
     */
    fun runLocalCommand(text: String): KaiReply? {
        val q = text.lowercase(Locale.getDefault()).trim().trim('.', '!', '?')
        if (q.isEmpty()) return null

        // Memory / Mom Mode
        MemoryStore.checkSpecialPhrase(q)?.let { return it }

        if (Regex("\\b(hello|hi|hey|hiya|good morning|good afternoon|good evening|how are you|who are you|what's your name|good boy|good dog)\\b").containsMatchIn(q)) {
            return KaiReply("happy_greeting", "Woof! I'm Kai, your Shiba buddy. Ask me to open an app, set a timer, or turn on the flashlight.")
        }
        if (Regex("\\b(goodbye|bye|see you|quiet|stop talking|be quiet)\\b").containsMatchIn(q)) {
            return KaiReply("idle", "Okay, I'll be right here.")
        }

        if (q.contains("flashlight") || q.contains("torch")) {
            val off = Regex("\\b(off|disable|stop|kill)\\b").containsMatchIn(q)
            return local("toggle_flashlight", JSONObject().put("enabled", (!off).toString()), if (off) "idle" else "tippy_taps")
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

        if (Regex("\\b(read (my |the )?screen|what('s| is) on (my |the )?screen)\\b").containsMatchIn(q)) {
            return local("read_screen", JSONObject(), "head_tilt")
        }
        if (Regex("\\b(take (a )?screenshot|screenshot)\\b").containsMatchIn(q)) {
            return local("system_nav", JSONObject().put("action", "screenshot"), "tippy_taps")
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
        val failed = result.startsWith("Could not") || result.startsWith("No ") || result.startsWith("Accessibility") ||
            result.startsWith("Unknown") || result.startsWith("Requires") || result.startsWith("Cannot")
        return KaiReply(if (failed) "head_tilt" else mood, result)
    }

    private fun safeExecute(tool: String, args: JSONObject): String = try {
        executeTool(tool, args)
    } catch (e: Exception) {
        "Could not do that: ${e.message ?: e.javaClass.simpleName}"
    }

    fun askGemini(apiKey: String, userMessage: String): KaiReply {
        val systemPrompt = """
You are Kai, a loyal, affectionate Shiba Inu AI assistant living on the user's phone.
You control the device using your tools (open apps, set timers/alarms, toggle flashlight, control music, read the screen, send SMS, go home/back/screenshot).
ALWAYS start your final answer with exactly one mood tag:
[mood:happy_greeting], [mood:tippy_taps], [mood:zoomies], [mood:walk], [mood:head_tilt], or [mood:idle].
Keep replies short and warm (1-2 sentences).
        """.trimIndent()

        val tools = JSONArray().put(
            JSONObject().put("functionDeclarations", JSONArray().apply {
                put(decl("open_app", "Open an installed app by name", mapOf("app_name" to "App name, e.g. Spotify, Chrome")))
                put(decl("set_timer", "Set a countdown timer", mapOf("minutes" to "Minutes", "label" to "Label")))
                put(decl("set_alarm", "Set an alarm", mapOf("hour" to "Hour 0-23", "minute" to "Minute 0-59", "label" to "Label")))
                put(decl("toggle_flashlight", "Turn flashlight on or off", mapOf("enabled" to "true or false")))
                put(decl("media_control", "Control music playback", mapOf("action" to "play_pause, next, or previous")))
                put(decl("read_screen", "Read text currently visible on screen", emptyMap()))
                put(decl("system_nav", "Navigate phone UI", mapOf("action" to "home, back, recents, notifications, or screenshot")))
                put(decl("send_sms", "Draft an SMS text", mapOf("phone_or_number" to "Phone number", "message" to "Message text")))
            })
        )

        val contents = JSONArray().put(
            JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
        )

        repeat(3) {
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                .put("tools", tools)
                .put("contents", contents)

            val resp = try {
                postGemini(apiKey, body)
            } catch (e: Exception) {
                return KaiReply("head_tilt", "I couldn't reach Gemini. Check the internet connection and API key.")
            }
            val candidate = resp.optJSONArray("candidates")?.optJSONObject(0)
                ?: return KaiReply("head_tilt", "Could not reach Gemini right now.")

            val content = candidate.getJSONObject("content")
            contents.put(content)

            val parts = content.getJSONArray("parts")
            var fnCall: JSONObject? = null
            val textSb = StringBuilder()

            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (p.has("functionCall")) fnCall = p.getJSONObject("functionCall")
                if (p.has("text")) textSb.append(p.getString("text"))
            }

            if (fnCall == null) {
                val raw = textSb.toString().trim()
                val regex = Regex("^\\[mood:([a-z_]+)]\\s*", RegexOption.IGNORE_CASE)
                val match = regex.find(raw)
                val mood = match?.groupValues?.get(1) ?: "happy_greeting"
                val clean = raw.replace(regex, "")
                return KaiReply(mood, clean)
            }

            val fnName = fnCall.getString("name")
            val fnArgs = fnCall.optJSONObject("args") ?: JSONObject()
            val result = safeExecute(fnName, fnArgs)

            contents.put(
                JSONObject().put("role", "user").put(
                    "parts", JSONArray().put(
                        JSONObject().put(
                            "functionResponse", JSONObject()
                                .put("name", fnName)
                                .put("response", JSONObject().put("result", result))
                        )
                    )
                )
            )
        }
        return KaiReply("happy_greeting", "Done!")
    }

    private fun decl(name: String, desc: String, props: Map<String, String>): JSONObject {
        val properties = JSONObject()
        val required = JSONArray()
        props.forEach { (k, v) ->
            properties.put(k, JSONObject().put("type", "STRING").put("description", v))
            required.put(k)
        }
        val params = JSONObject().put("type", "OBJECT").put("properties", properties)
        if (required.length() > 0) params.put("required", required)
        return JSONObject().put("name", name).put("description", desc).put("parameters", params)
    }

    private fun postGemini(apiKey: String, payload: JSONObject): JSONObject {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json")
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
        }
        conn.outputStream.use { it.write(payload.toString().toByteArray()) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return JSONObject(stream.bufferedReader().readText())
    }

    private fun executeTool(name: String, args: JSONObject): String {
        return when (name) {
            "open_app" -> openAppByName(args.optString("app_name"))
            "set_timer" -> {
                val explicitSeconds = args.optInt("seconds", -1)
                val seconds = if (explicitSeconds > 0) explicitSeconds else {
                    (args.optString("minutes", "1").toIntOrNull() ?: 1) * 60
                }
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                    putExtra(AlarmClock.EXTRA_MESSAGE, args.optString("label", "Kai Timer"))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                val label = if (seconds >= 60 && seconds % 60 == 0) "${seconds / 60} minute(s)" else "$seconds second(s)"
                "Timer set for $label."
            }
            "set_alarm" -> {
                val h = args.optString("hour", "8").toIntOrNull() ?: 8
                val m = args.optString("minute", "0").toIntOrNull() ?: 0
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, h)
                    putExtra(AlarmClock.EXTRA_MINUTES, m)
                    putExtra(AlarmClock.EXTRA_MESSAGE, args.optString("label", "Kai Alarm"))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Alarm set for $h:$m."
            }
            "toggle_flashlight" -> {
                val on = args.optString("enabled", "true").equals("true", ignoreCase = true)
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val camId = cm.cameraIdList.firstOrNull() ?: return "No flashlight found"
                cm.setTorchMode(camId, on)
                if (on) "Flashlight turned on" else "Flashlight turned off"
            }
            "media_control" -> {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val keyCode = when (args.optString("action").lowercase()) {
                    "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                    "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                }
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                "Media command sent"
            }
            "read_screen" -> KaiAccessibilityService.instance?.readVisibleScreenText() ?: "Accessibility not enabled."
            "system_nav" -> KaiAccessibilityService.instance?.doGlobal(args.optString("action")) ?: "Accessibility not enabled."
            "send_sms" -> {
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${args.optString("phone_or_number")}")).apply {
                    putExtra("sms_body", args.optString("message"))
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Opened SMS composer"
            }
            else -> "Unknown tool"
        }
    }

    private fun openAppByName(query: String): String {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().contains(query, ignoreCase = true) }
            ?: return "Could not find app $query"
        val launch = pm.getLaunchIntentForPackage(match.activityInfo.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return "Cannot launch $query"
        context.startActivity(launch)
        return "Opened ${match.loadLabel(pm)}"
    }
}