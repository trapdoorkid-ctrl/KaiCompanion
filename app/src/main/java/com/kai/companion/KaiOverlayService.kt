package com.kai.companion

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.webkit.JavascriptInterface
import android.app.KeyguardManager
import android.view.GestureDetector
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.webkit.WebViewAssetLoader
import java.util.Locale
import kotlin.math.abs

class KaiOverlayService : Service() {

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private lateinit var wm: WindowManager
    private lateinit var container: FrameLayout
    private lateinit var webView: WebView
    private lateinit var bubble: TextView
    private lateinit var params: WindowManager.LayoutParams
    private var speechRecognizer: SpeechRecognizer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTapTime = 0L
    private val hideBubbleRunnable = Runnable { bubble.visibility = View.GONE }
    private var pettingGestureDetector: GestureDetector? = null
    private var isPetting = false
        private var sidebarView: WebView? = null
    private var isSidebarOpen = false
    private var sidebarParams: WindowManager.LayoutParams? = null

    override fun onCreate() {
        super.onCreate()
        startNotification()
        setupOverlay()
    }

    private fun startNotification() {
        val chId = "kai_overlay"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(chId, "Kai Companion", NotificationManager.IMPORTANCE_LOW))
        val notif = NotificationCompat.Builder(this, chId)
            .setContentTitle("Kai is hanging out")
            .setContentText("Tap Kai to speak, double-tap for zoomies")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
        startForeground(101, notif)
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupOverlay() {
                pettingGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (abs(dx) > 15) {
                    if (!isPetting) {
                        isPetting = true
                        runJs("window.setState('happy_greeting'); window.playKaiSound('whine_happy');")
                        showBubble("*Happy Whines*")
                        mainHandler.postDelayed({ isPetting = false }, 2000)
                    }
                }
                return false
            }
        })
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val density = resources.displayMetrics.density
        val sizePx = (230 * density).toInt()

        val dm = resources.displayMetrics
        params = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((dm.widthPixels - sizePx) / 2).coerceAtLeast(0)
            y = (dm.heightPixels * 0.32f).toInt()
        }

        container = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Kai Shiba Inu Assistant. Tap to talk, double-tap for zoomies, or drag to move."
        }

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            addJavascriptInterface(object {
                @JavascriptInterface
                fun getSoundFiles(): String = this@KaiOverlayService.soundFilesJson()
            }, "KaiAndroid")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    return assetLoader.shouldInterceptRequest(request.url)
                }
            }
            loadUrl("https://appassets.androidplatform.net/assets/kai.html")
        }

        bubble = TextView(this).apply {
            visibility = View.GONE
            setBackgroundColor(0xEEFFFFFF.toInt())
            setTextColor(0xFF111827.toInt())
            textSize = 12f
            setPadding(24, 14, 24, 14)
        }

        container.addView(webView, FrameLayout.LayoutParams(-1, -1))
        container.addView(bubble, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        var initX = 0; var initY = 0
        var touchX = 0f; var touchY = 0f
        var moved = false

                webView.setOnTouchListener { _, ev ->
            pettingGestureDetector?.onTouchEvent(ev)
            when (ev.action) {
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    touchX = ev.rawX; touchY = ev.rawY
                    moved = false
                    true
                }
                                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    if (dx < -150 && !isSidebarOpen) toggleSidebar() // Swipe left to open
                    params.x = initX + dx
                    params.y = initY + dy
                    safeUpdateLayout()
                    true
                }
                    safeUpdateLayout()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime < 350) {
                            triggerScreenZoomies()
                        } else {
                            startListening()
                        }
                        lastTapTime = now
                    }
                    true
                }
                else -> false
            }
        }

        wm.addView(container, params)
        isRunning = true
        mainHandler.postDelayed({
            val hasKey = getSharedPreferences("kai_prefs", MODE_PRIVATE).getString("gemini_key", "").orEmpty().isNotBlank()
            showBubble(
                if (hasKey) "Woof! Tap me to talk, double-tap for zoomies."
                else "Woof! Tap me to talk. Add a free Gemini key in Kai for smart replies."
            )
        }, 1600)
    }

    private fun soundFilesJson(): String {
        val audioExt = setOf("wav", "mp3", "m4a", "ogg", "aac", "opus", "flac")
        val names = try {
            assets.list("sounds")?.filter { n ->
                audioExt.contains(n.substringAfterLast('.', "").lowercase(Locale.US))
            }?.sorted() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        return org.json.JSONArray(names).toString()
    }

    private fun soundForMood(mood: String): String = when (mood) {
        "happy_greeting", "airplane_ears", "walk", "play_bow" -> "whine_happy"
        "tippy_taps", "zoomies" -> "bark_excited"
        "head_tilt" -> "huff_sass"
        "idle" -> "pant_soft"
        else -> "bark_excited"
    }

    private fun triggerScreenZoomies() {
        val screenW = resources.displayMetrics.widthPixels
        val startX = params.x
        val maxX = (screenW - params.width).coerceAtLeast(100)

        runJs("window.setState('zoomies'); window.setFacing(1); window.playKaiSound('bark_excited');")

        val anim = ValueAnimator.ofInt(startX, maxX, 20, startX).apply {
            duration = 3600
            interpolator = AccelerateDecelerateInterpolator()
            var prev = startX
            addUpdateListener { va ->
                val cur = va.animatedValue as Int
                if (cur > prev + 4) runJs("window.setFacing(1);")
                else if (cur < prev - 4) runJs("window.setFacing(-1);")
                prev = cur
                params.x = cur
                safeUpdateLayout()
            }
        }
        anim.start()
        mainHandler.postDelayed({ runJs("window.setState('idle'); window.setFacing(0);") }, 3700)
    }

    private fun startListening() {
        runJs("window.setState('head_tilt'); window.playKaiSound('bark_excited');")
        showBubble("Listening...")

        mainHandler.post {
            speechRecognizer?.destroy()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!spoken.isNullOrBlank()) handleQuery(spoken)
                    }
                    override fun onError(error: Int) {
                        runJs("window.setState('happy_greeting');")
                        showBubble("Tap me anytime to talk!")
                    }
                    override fun onReadyForSpeech(p0: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(p0: Float) {}
                    override fun onBufferReceived(p0: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(p0: Bundle?) {}
                    override fun onEvent(p0: Int, p1: Bundle?) {}
                })
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            }
            speechRecognizer?.startListening(intent)
        }
    }

    private fun handleQuery(text: String) {
        val key = getSharedPreferences("kai_prefs", MODE_PRIVATE).getString("gemini_key", "") ?: ""
        val tools = DeviceTools(this)
        if (key.isBlank()) {
            val local = tools.runLocalCommand(text)
            respond(
                local ?: DeviceTools.KaiReply(
                    "head_tilt",
                    "I can do basic commands offline. Add a free Gemini key in the Kai app for smart replies."
                )
            )
            return
        }
        showBubble("...")
        Thread {
            var reply = try {
                tools.askGemini(key, text)
            } catch (e: Exception) {
                DeviceTools.KaiReply("head_tilt", "Something went wrong. Check your Gemini key in the Kai app.")
            }
            // If Gemini is unreachable/offline, still handle basic commands locally.
            if (reply.text.startsWith("I couldn't reach") || reply.text.startsWith("Could not reach") || reply.text.startsWith("Something went wrong")) {
                val local = tools.runLocalCommand(text)
                if (local != null) reply = local
            }
            mainHandler.post { respond(reply) }
        }.start()
    }

    private fun respond(reply: DeviceTools.KaiReply) {
        if (reply.mood == "zoomies") {
            triggerScreenZoomies()
        } else {
            runJs("window.setState('${reply.mood}'); window.playKaiSound('${soundForMood(reply.mood)}');")
        }
        showBubble(reply.text)
    }

    private fun showBubble(msg: String) {
        mainHandler.post {
            bubble.text = msg
            bubble.visibility = View.VISIBLE
            mainHandler.removeCallbacks(hideBubbleRunnable)
            mainHandler.postDelayed(hideBubbleRunnable, 6000)
        }
    }

    private fun runJs(js: String) {
        mainHandler.post { webView.evaluateJavascript(js, null) }
    }

    private fun safeUpdateLayout() {
        try { wm.updateViewLayout(container, params) } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        try { wm.removeView(container) } catch (_: Exception) {}
        speechRecognizer?.destroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
    private fun setupSidebar() {
        val dm = resources.displayMetrics
        val sw = (dm.widthPixels * 0.85).toInt()
        sidebarParams = WindowManager.LayoutParams(
            sw, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = -sw // Start offscreen
        }

        sidebarView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            setBackgroundColor(0xFF111827.toInt())
            webViewClient = WebViewClient()
            loadUrl("https://appassets.androidplatform.net/assets/dashboard.html")
        }
    }

    private fun toggleSidebar() {
        if (sidebarView?.parent == null) {
            setupSidebar()
            wm.addView(sidebarView, sidebarParams)
        }
        val sw = sidebarParams?.width ?: 0
        isSidebarOpen = !isSidebarOpen
        val startX = if (isSidebarOpen) -sw else 0
        val endX = if (isSidebarOpen) 0 else -sw
        
        ValueAnimator.ofInt(startX, endX).apply {
            duration = 300
            addUpdateListener { va ->
                sidebarParams?.x = va.animatedValue as Int
                if (sidebarView?.parent != null) wm.updateViewLayout(sidebarView, sidebarParams)
            }
            start()
        }
    }
    private fun showConfirmDialog(msg: String, onConfirm: () -> Unit) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xEE111827.toInt())
            setPadding(40, 40, 40, 40)
            gravity = Gravity.CENTER
        }
        val tv = TextView(this).apply {
            text = msg
            setTextColor(Color.WHITE)
            textSize = 16f
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 40, 0, 0)
        }
        val btnCancel = Button(this).apply { text = "Cancel" }
        val btnOk = Button(this).apply { text = "Allow" }
        
        row.addView(btnCancel)
        row.addView(btnOk)
        root.addView(tv)
        root.addView(row)
        
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(root, p)
        
        btnCancel.setOnClickListener { wm.removeView(root) }
        btnOk.setOnClickListener {
            wm.removeView(root)
            onConfirm()
        }
    }