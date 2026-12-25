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

class DeviceTools(private val context: Context) {

    data class KaiReply(val mood: String, val text: String)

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
            val result = try {
                executeTool(fnName, fnArgs)
            } catch (e: Exception) {
                "Could not do that: ${e.message ?: e.javaClass.simpleName}"
            }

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
                val mins = args.optString("minutes", "1").toIntOrNull() ?: 1
                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                    putExtra(AlarmClock.EXTRA_LENGTH, mins * 60)
                    putExtra(AlarmClock.EXTRA_MESSAGE, args.optString("label", "Kai Timer"))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                "Timer set for $mins minute(s)."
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