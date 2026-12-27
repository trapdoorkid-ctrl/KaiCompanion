package com.kai.companion

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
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
import android.view.animation.LinearInterpolator
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.provider.Settings
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.util.Locale
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class KaiOverlayService : Service() {

    companion object {
        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var instance: KaiOverlayService? = null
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

    private val assetLoader: WebViewAssetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
    }

    // Screen metrics
    private var density = 1f
    private var screenW = 0
    private var screenH = 0

    // Sidebar dashboard
    private var sidebarWeb: WebView? = null
    private var sidebarParams: WindowManager.LayoutParams? = null
    private var sidebarAnim: ValueAnimator? = null
    private var sidebarCollapsed = false
    private var sidebarWidth = 0
    private var handleWidth = 0

    // Natural behavior engine
    private val random = Random()
    private var lastTouchAt = 0L
    private var listening = false
    private var thinking = false
    private var zoomies = false
    private var dragging = false
    private var behavior = "idle"
    private var currentActivity = "Idle"
    private var behaviorUntil = 0L
    private var nextIdleDecisionAt = 0L
    private var behaviorToken = 0
    private var moveAnim: ValueAnimator? = null
    private var zoomiesAnim: ValueAnimator? = null

    // Confirmation prompt (destructive taps) + JS speed/facing sync throttle
    private var confirmView: View? = null
    private var confirmLatch: CountDownLatch? = null
    private var confirmTimeout: Runnable? = null
    private var lastSyncJsAt = 0L
    private var lastSentSpeedDp = -1f
    private var lastTravelDir = 0

    private val behaviorRunnable = object : Runnable {
        override fun run() {
            mainHandler.postDelayed(this, 450)
            tickBehavior()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // Any destructive tap Kai tries gets routed through the on-screen
        // "Kai wants to tap X — Do it / Cancel" prompt below.
        KaiAccessibilityService.confirmHandler = { message -> requestConfirmation(message) }
        startNotification()
        refreshMetrics()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        lastTouchAt = System.currentTimeMillis()
        nextIdleDecisionAt = lastTouchAt + 7000
        setupOverlay()
        setupSidebar()
        mainHandler.postDelayed(behaviorRunnable, 2500)
    }

    private fun refreshMetrics() {
        val dm = resources.displayMetrics
        density = dm.density
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        handleWidth = (26 * density).toInt()
        sidebarWidth = minOf((screenW * 0.42f).toInt(), (220 * density).toInt())
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshMetrics()
        val p = sidebarParams ?: return
        p.width = sidebarWidth
        p.x = if (sidebarCollapsed) screenW - handleWidth else screenW - sidebarWidth
        val wv = sidebarWeb
        if (wv != null && wv.parent != null) {
            try {
                wm.updateViewLayout(wv, p)
            } catch (_: Exception) {}
        }
        params.x = params.x.coerceIn(0, (screenW - params.width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (screenH - params.height).coerceAtLeast(0))
        safeUpdateLayout()
    }

    private fun startNotification() {
        val chId = "kai_overlay"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(chId, "Kai Companion", NotificationManager.IMPORTANCE_LOW))
        val notif = NotificationCompat.Builder(this, chId)
            .setContentTitle("Kai is hanging out")
            .setContentText("Tap Kai to talk, double-tap for zoomies. Dashboard is on the right.")
            .setSmallIcon(android.R.drawable.sym_def_app_icon)
            .build()
        startForeground(101, notif)
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupOverlay() {
        val sizePx = (230 * density).toInt()

        params = WindowManager.LayoutParams(
            sizePx, sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screenW - sizePx) / 2).coerceAtLeast(0)
            y = (screenH * 0.32f).toInt()
        }

        container = FrameLayout(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Kai Shiba Inu Assistant. Tap to talk, double-tap for zoomies, or drag to move."
        }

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
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    touchX = ev.rawX; touchY = ev.rawY
                    moved = false
                    dragging = false
                    interruptForTouch()
                    // Kai looks toward where you touched him.
                    val lookDx = ev.rawX - (params.x + params.width / 2f)
                    val lookDy = ev.rawY - (params.y + params.height / 2f)
                    runJs("window.setLook && window.setLook($lookDx, $lookDy);")
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) {
                        moved = true
                        dragging = true
                    }
                    params.x = initX + dx
                    params.y = initY + dy
                    safeUpdateLayout()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    dragging = false
                    if (!moved) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapTime < 350) {
                            triggerScreenZoomies()
                        } else {
                            startListening()
                        }
                        lastTapTime = now
                    } else {
                        val now = System.currentTimeMillis()
                        lastTouchAt = now
                        nextIdleDecisionAt = now + 5500 + random.nextInt(2500)
                        params.x = params.x.coerceIn(0, (screenW - params.width).coerceAtLeast(0))
                        params.y = params.y.coerceIn(0, (screenH - params.height).coerceAtLeast(0))
                        safeUpdateLayout()
                        runJs("window.setFacing(0); window.setState('idle'); window.setSpeed(0);")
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupSidebar() {
        val p = WindowManager.LayoutParams(
            sidebarWidth, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - sidebarWidth
            y = 0
        }
        sidebarParams = p

        val web = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            addJavascriptInterface(object {
                @JavascriptInterface
                fun action(name: String) {
                    mainHandler.post { this@KaiOverlayService.handleSidebarAction(name) }
                }

                @JavascriptInterface
                fun toggle() {
                    mainHandler.post { this@KaiOverlayService.toggleSidebar() }
                }
            }, "KaiSidebar")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    return assetLoader.shouldInterceptRequest(request.url)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    view.evaluateJavascript(
                        "window.setSidebarCollapsed && window.setSidebarCollapsed(" + (if (sidebarCollapsed) "true" else "false") + ")",
                        null
                    )
                    pushStatus()
                }
            }
            loadUrl("https://appassets.androidplatform.net/assets/sidebar.html")
        }
        sidebarWeb = web
        wm.addView(web, p)
    }

    private fun pushStatus() {
        val controlOn = KaiAccessibilityService.instance != null
        val js = "window.updateSidebarStatus && window.updateSidebarStatus(" +
            JSONObject.quote(currentActivity) + "," + JSONObject.quote(behavior) + "," +
            (if (controlOn) "true" else "false") + ")"
        sidebarWeb?.evaluateJavascript(js, null)
    }

    private fun toggleSidebar() {
        setSidebarCollapsed(!sidebarCollapsed)
    }

    private fun setSidebarCollapsed(collapsed: Boolean) {
        sidebarCollapsed = collapsed
        val p = sidebarParams ?: return
        val targetX = if (collapsed) screenW - handleWidth else screenW - sidebarWidth
        sidebarAnim?.cancel()
        if (!collapsed) {
            sidebarWeb?.evaluateJavascript("window.setSidebarCollapsed && window.setSidebarCollapsed(false)", null)
            nudgeKaiIntoView()
        }
        val anim = ValueAnimator.ofInt(p.x, targetX).apply {
            duration = 280
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { va ->
                p.x = va.animatedValue as Int
                val wv = sidebarWeb
                if (wv != null && wv.parent != null) {
                    try {
                        wm.updateViewLayout(wv, p)
                    } catch (_: Exception) {}
                }
            }
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (collapsed) {
                    sidebarWeb?.evaluateJavascript("window.setSidebarCollapsed && window.setSidebarCollapsed(true)", null)
                }
                p.x = targetX
                val wv = sidebarWeb
                if (wv != null && wv.parent != null) {
                    try {
                        wm.updateViewLayout(wv, p)
                    } catch (_: Exception) {}
                }
            }
        })
        sidebarAnim = anim
        anim.start()
    }

    private fun nudgeKaiIntoView() {
        val maxX = wanderMaxX()
        if (params.x <= maxX) return
        behaviorToken++
        moveAnim?.cancel()
        moveAnim = null
        if (behavior == "walk" || behavior == "sniff_walk") {
            behavior = "idle"
            currentActivity = "Idle"
            runJs("window.setFacing(0); window.setState('idle'); window.setSpeed(0);")
            pushStatus()
        }
        val sx = params.x
        ValueAnimator.ofInt(sx, maxX).apply {
            duration = 340
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { va ->
                params.x = va.animatedValue as Int
                safeUpdateLayout()
            }
        }.start()
    }

    private fun handleSidebarAction(name: String) {
        val now = System.currentTimeMillis()
        lastTouchAt = now
        when (name) {
            // Device control (same pipeline as voice commands)
            "read_screen" -> voiceTextCommand("read my screen")
            "screenshot" -> voiceTextCommand("take a screenshot")
            "home" -> voiceTextCommand("go home")
            "back" -> voiceTextCommand("go back")
            "scroll_up" -> voiceTextCommand("scroll up")
            "scroll_down" -> voiceTextCommand("scroll down")
            "full_control" -> {
                if (KaiAccessibilityService.instance != null) {
                    showBubble("Full Device Control is ON — Kai can tap, swipe, scroll and type for you. Try: \"tap ...\", \"scroll down\", \"type ...\".")
                } else {
                    showBubble("Turn on Kai under Installed apps in Accessibility settings, then press Back — Kai will be able to control the phone.")
                    try {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }
            }
            "talk" -> startListening()
            "pet" -> petKai()
            "zoomies" -> {
                cancelForSidebar()
                triggerScreenZoomies()
            }
            "nap" -> {
                cancelForSidebar()
                setBehavior("nap", "Curled up napping")
                behaviorUntil = now + 24000 + random.nextInt(16000)
                playSound("sigh")
            }
            "sniff" -> {
                cancelForSidebar()
                startWander(now, true)
            }
            "walk" -> {
                cancelForSidebar()
                startWander(now, false)
            }
            "sit" -> {
                cancelForSidebar()
                setBehavior("sit", "Sitting and watching")
                behaviorUntil = now + 9000
                playSound("pant_soft")
            }
            "stretch" -> {
                cancelForSidebar()
                setBehavior("stretch", "Having a big stretch")
                behaviorUntil = now + 2400
                playSound("sigh")
            }
            "dashboard" -> {
                try {
                    startActivity(Intent(this, DashboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {}
            }
            "sleep" -> stopSelf()
            "toggle" -> toggleSidebar()
        }
    }

    private fun cancelForSidebar() {
        behaviorToken++
        moveAnim?.cancel()
        moveAnim = null
        zoomies = false
        zoomiesAnim?.cancel()
        zoomiesAnim = null
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {}
        listening = false
        thinking = false
        nextIdleDecisionAt = System.currentTimeMillis() + 60000
    }

    private fun petKai() {
        val now = System.currentTimeMillis()
        cancelForSidebar()
        lastTouchAt = now
        behavior = "petting"
        currentActivity = "Getting pets"
        runJs("window.setFacing(0); window.setState('happy_greeting'); window.setSpeed(0); window.playKaiSound('whine_happy');")
        showBubble("*happy tail wags*")
        behaviorUntil = now + 3200
        pushStatus()
    }

    // ---------------- Confirmation prompt for destructive taps ----------------

    /**
     * Blocks a background tool thread until the user taps Do it / Cancel on
     * the floating prompt. Times out (deny) after 30 seconds. Wired into
     * KaiAccessibilityService.confirmHandler in onCreate.
     */
    private fun requestConfirmation(message: String): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Never block the UI thread (buttons need it). Tools run on
            // background threads, so this is only a defensive fallback.
            showBubble("Kai wants to check something with you first — look for the prompt at the bottom.")
            return false
        }
        val answer = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        confirmLatch = latch
        val timeout = Runnable {
            dismissConfirm()
            latch.countDown()
        }
        confirmTimeout = timeout
        mainHandler.post { showConfirm(message, answer, latch) }
        mainHandler.postDelayed(timeout, 30000)
        try {
            latch.await(32, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
        mainHandler.removeCallbacks(timeout)
        confirmTimeout = null
        confirmLatch = null
        return answer.get()
    }

    private fun showConfirm(message: String, answer: AtomicBoolean, latch: CountDownLatch) {
        dismissConfirm()
        val pad = (14 * density).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setColor(0xF21C1712.toInt())
                setStroke((2 * density).toInt(), 0xFFE8733A.toInt())
            }
        }
        val text = TextView(this).apply {
            text = "$message.\nThis could delete, buy or send something. Only tap Do it if that's really what you asked Kai for."
            setTextColor(Color.WHITE)
            textSize = 14f
            setPadding(0, 0, 0, pad)
        }
        fun styledButton(label: String, bg: Int): Button = Button(this@KaiOverlayService).apply {
            this.text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 14 * density
                setColor(bg)
            }
        }
        val cancelBtn = styledButton("Cancel", 0xFF3A2F22.toInt()).apply {
            setOnClickListener {
                answer.set(false)
                dismissConfirm()
                latch.countDown()
            }
        }
        val okBtn = styledButton("Do it", 0xFFE8733A.toInt()).apply {
            setOnClickListener {
                answer.set(true)
                dismissConfirm()
                latch.countDown()
            }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(cancelBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = pad / 2 })
        row.addView(okBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = pad / 2 })
        panel.addView(text)
        panel.addView(row)
        val width = (screenW - 32 * density).toInt().coerceAtLeast((240 * density).toInt())
        val lp = WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (26 * density).toInt()
        }
        try {
            wm.addView(panel, lp)
            confirmView = panel
        } catch (_: Exception) {
            latch.countDown() // deny if we cannot show the prompt
        }
    }

    private fun dismissConfirm() {
        val v = confirmView ?: return
        confirmView = null
        try {
            wm.removeView(v)
        } catch (_: Exception) {
        }
    }

    // ---------------- Gait sync (Android movement <-> JS walk clip) ----------------

    /** Throttled: tells the WebGL layer Kai's real speed/direction so stride matches. */
    private fun syncGaitToJs(speedDpPerSec: Float, dirX: Float, dirY: Float) {
        val now = System.currentTimeMillis()
        if (now - lastSyncJsAt < 110) return
        lastSyncJsAt = now
        val dx = dirX.toFloat()
        val dy = dirY.toFloat()
        // kai.html v2 (22-clip bake): cadence follows real screen speed via setSpeed(dp/s);
        // facing follows the sign of horizontal travel.
        runJs("window.setSpeed && window.setSpeed(${speedDpPerSec.toDouble()});")
        val len = hypot(dx.toDouble(), dy.toDouble())
        if (len > 1e-4) {
            val nx = dx / len
            if (abs(nx) > 0.2) {
                val face = if (nx > 0) 1 else -1
                if (face != lastTravelDir) {
                    lastTravelDir = face
                    runJs("window.setFacing($face);")
                }
            }
        }
    }

    private fun syncGaitStop() {
        lastSentSpeedDp = 0f
        runJs("window.setSpeed && window.setSpeed(0);")
    }

    // ---------------- Natural behavior engine ----------------

    private fun wanderMaxX(): Int {
        val visibleRight = if (sidebarCollapsed) screenW - handleWidth else screenW - sidebarWidth
        return (visibleRight - params.width).coerceAtLeast(0)
    }

    private fun setBehavior(state: String, activity: String) {
        behavior = state
        currentActivity = activity
        runJs("window.setState('$state'); window.setSpeed(0);")
        pushStatus()
    }

    private fun playSound(type: String) {
        runJs("window.playKaiSound('$type');")
    }

    private fun interruptForTouch() {
        val now = System.currentTimeMillis()
        lastTouchAt = now
        nextIdleDecisionAt = now + 6000 + random.nextInt(3000)
        if (behavior != "idle" && behavior != "listening" && behavior != "thinking" && behavior != "zoomies") {
            behaviorToken++
            moveAnim?.cancel()
            moveAnim = null
            behavior = "idle"
            currentActivity = "Idle"
            runJs("window.setFacing(0); window.setState('idle'); window.setSpeed(0);")
            pushStatus()
        }
    }

    private fun tickBehavior() {
        val now = System.currentTimeMillis()
        if (listening || thinking || zoomies || dragging) return
        if (behavior == "walk" || behavior == "sniff_walk") return

        if (behavior != "idle") {
            if (now >= behaviorUntil) {
                if (behavior == "nap") {
                    // Wake up with a big stretch, then wander off.
                    setBehavior("stretch", "Stretching awake")
                    playSound("sigh")
                    behaviorUntil = now + 2300
                } else {
                    resetToIdle(1500 + random.nextInt(2500), true)
                }
            }
            return
        }

        if (now < nextIdleDecisionAt) return
        if (now - lastTouchAt < 5000) {
            nextIdleDecisionAt = lastTouchAt + 6000 + random.nextInt(3000)
            return
        }
        chooseNextBehavior(now)
    }

    private fun resetToIdle(delayMs: Int, faceFront: Boolean) {
        behaviorToken++
        moveAnim?.cancel()
        moveAnim = null
        val now = System.currentTimeMillis()
        behavior = "idle"
        currentActivity = "Idle"
        if (faceFront) runJs("window.setFacing(0); window.setState('idle'); window.setSpeed(0);")
        else runJs("window.setState('idle'); window.setSpeed(0);")
        nextIdleDecisionAt = now + delayMs
        pushStatus()
    }

    private fun chooseNextBehavior(now: Long) {
        val roll = random.nextInt(100)
        when {
            roll < 22 -> {
                // Curl up and nap
                behaviorToken++
                moveAnim?.cancel(); moveAnim = null
                setBehavior("nap", "Curled up napping")
                behaviorUntil = now + 20000 + random.nextInt(22000)
                playSound("sigh")
            }
            roll < 34 -> {
                behaviorToken++
                moveAnim?.cancel(); moveAnim = null
                setBehavior("sit", "Sitting and watching")
                behaviorUntil = now + 5000 + random.nextInt(6000)
                playSound("pant_soft")
            }
            roll < 64 -> startWander(now, false)
            roll < 80 -> startWander(now, true)
            roll < 88 -> {
                behaviorToken++
                moveAnim?.cancel(); moveAnim = null
                setBehavior("stretch", "Having a big stretch")
                behaviorUntil = now + 2000 + random.nextInt(800)
                playSound("sigh")
            }
            roll < 94 -> {
                behaviorToken++
                moveAnim?.cancel(); moveAnim = null
                setBehavior("shake", "Shaking off")
                behaviorUntil = now + 1400
                playSound("huff_sass")
            }
            else -> {
                behaviorToken++
                moveAnim?.cancel(); moveAnim = null
                setBehavior("alert", "Listening to something")
                behaviorUntil = now + 2500 + random.nextInt(1500)
                playSound("huff_sass")
            }
        }
    }

private fun startWander(now: Long, sniffMode: Boolean) {
        val minX = (6 * density).toInt()
        val maxX = wanderMaxX().coerceAtLeast(minX)
        val minY = (28 * density).toInt()
        val maxY = (screenH - params.height - (72 * density).toInt()).coerceAtLeast(minY)
        val curX = params.x.toFloat()
        val curY = params.y.toFloat()

        var tx = curX
        var ty = curY
        val minDist = 90 * density
        val maxDist = 430 * density
        for (i in 0 until 12) {
            val cx = (minX + random.nextInt((maxX - minX).coerceAtLeast(0) + 1)).toFloat()
            val cy = (minY + random.nextInt((maxY - minY).coerceAtLeast(0) + 1)).toFloat()
            val d = hypot((cx - curX).toDouble(), (cy - curY).toDouble())
            if (d >= minDist.toDouble() || i == 11) {
                tx = cx
                ty = cy
                if (d <= maxDist.toDouble()) break
            }
        }

        val dx = tx - curX
        val dy = ty - curY
        val dist = hypot(dx.toDouble(), dy.toDouble())
        if (dist < 4.0) {
            behaviorToken++
            setBehavior("sniff_ground", "Sniffing something interesting")
            behaviorUntil = now + 2600 + random.nextInt(2200)
            playSound("sniff")
            return
        }

        // Quadratic bezier with a sideways control point: Kai arcs around
        // instead of cutting straight lines, and his walk-cycle speed is
        // streamed to the WebGL layer so paws match ground speed.
        val len = dist.toFloat().coerceAtLeast(1f)
        val bend = (random.nextFloat() - 0.5f) * len * 0.45f
        val pxn = -dy / len
        val pyn = dx / len
        val cxp = ((curX + tx) / 2f + pxn * bend).coerceIn(minX.toFloat(), maxX.toFloat())
        val cyp = ((curY + ty) / 2f + pyn * bend).coerceIn(minY.toFloat(), maxY.toFloat())
        fun bez(f: Float): Pair<Float, Float> {
            val a = (1f - f) * (1f - f)
            val b = 2f * (1f - f) * f
            val c = f * f
            return (a * curX + b * cxp + c * tx) to (a * curY + b * cyp + c * ty)
        }
        fun bezDeriv(f: Float): Pair<Float, Float> =
            (2f * (1f - f) * (cxp - curX) + 2f * f * (tx - cxp)) to
                (2f * (1f - f) * (cyp - curY) + 2f * f * (ty - cyp))

        var pathLen = 0.0
        var prevP = bez(0f)
        for (i in 1..24) {
            val p2 = bez(i / 24f)
            pathLen += hypot((p2.first - prevP.first).toDouble(), (p2.second - prevP.second).toDouble())
            prevP = p2
        }
        val speedDpPerSec = if (sniffMode) 36.0 else 92.0
        val moveDuration = ((pathLen / (speedDpPerSec * density)) * 1000.0).toLong().coerceIn(900L, 8000L)

        val token = ++behaviorToken
        moveAnim?.cancel()
        moveAnim = null
        behavior = if (sniffMode) "sniff_walk" else "walk"
        currentActivity = if (sniffMode) "Sniffing around" else "Going for a stroll"
        runJs("window.setState('$behavior');")
        if (sniffMode) playSound("sniff")
        pushStatus()

        var lastX = curX
        var lastY = curY
        var lastT = 0L
        var smoothSpeed = 0f
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = moveDuration
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                val (x2, y2) = bez(f)
                val tNow = va.currentPlayTime
                val dtSec = (tNow - lastT) / 1000f
                if (dtSec > 0.005f) {
                    val inst = hypot((x2 - lastX).toDouble(), (y2 - lastY).toDouble()).toFloat() / dtSec / density
                    smoothSpeed = if (lastT == 0L) inst else smoothSpeed * 0.65f + inst * 0.35f
                    lastX = x2
                    lastY = y2
                    lastT = tNow
                }
                params.x = x2.toInt()
                params.y = y2.toInt()
                safeUpdateLayout()
                val (ddx, ddy) = bezDeriv(f)
                syncGaitToJs(smoothSpeed, ddx, ddy)
            }
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (token != behaviorToken) return
                moveAnim = null
                syncGaitStop()
                onArrived(sniffMode)
            }
        })
        moveAnim = anim
        anim.start()
    }

    private fun onArrived(sniffMode: Boolean) {
        val now = System.currentTimeMillis()
        val roll = random.nextInt(100)
        when {
            sniffMode || roll < 55 -> {
                setBehavior("sniff_ground", "Sniffing something interesting")
                behaviorUntil = now + 2400 + random.nextInt(2600)
                playSound("sniff")
            }
            roll < 75 -> {
                setBehavior("alert", "Watching the screen")
                behaviorUntil = now + 2200 + random.nextInt(1600)
                playSound("huff_sass")
            }
            else -> resetToIdle(1400 + random.nextInt(2600), true)
        }
    }

    // ---------------- Voice / chat ----------------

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
        "tippy_taps", "zoomies", "bark" -> "bark_excited"
        "head_tilt", "alert", "shake", "thinking" -> "huff_sass"
        "sit" -> "pant_soft"
        "nap", "stretch" -> "sigh"
        "sniff_ground", "sniff_walk" -> "sniff"
        "idle" -> "pant_soft"
        else -> "bark_excited"
    }

private fun triggerScreenZoomies() {
        val token = ++behaviorToken
        moveAnim?.cancel()
        moveAnim = null
        syncGaitStop()
        listening = false
        thinking = false
        zoomies = true
        behavior = "zoomies"
        currentActivity = "Zoomies!"
        pushStatus()

        // A rounded-rectangle lap around the free area left of the sidebar:
        // burst acceleration, fast middle, skidding stop back at the start.
        val l = (14 * density).toFloat()
        val r = wanderMaxX().coerceAtLeast((l + 10 * density).toInt()).toFloat()
        val t = (30 * density).toFloat()
        val b = (screenH - params.height - (80 * density).toInt()).coerceAtLeast((t + 10 * density).toInt()).toFloat()
        val rad = min(90 * density, min((r - l) / 2f, (b - t) / 2f)).coerceAtLeast(6f)

        val pts = mutableListOf<Pair<Float, Float>>()
        fun addLine(x1: Float, y1: Float, x2: Float, y2: Float) {
            val segLen = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
            val steps = maxOf(1, (segLen / (14 * density)).toInt())
            for (i in 0 until steps) {
                val f = i / steps.toFloat()
                pts.add((x1 + (x2 - x1) * f) to (y1 + (y2 - y1) * f))
            }
        }
        fun addArc(cx: Float, cy: Float, startDeg: Float) {
            val steps = 8
            for (i in 0 until steps) {
                val a = Math.toRadians((startDeg + i * 90f / steps).toDouble())
                pts.add((cx + rad * cos(a.toFloat())) to (cy + rad * sin(a.toFloat())))
            }
        }
        addLine(l + rad, t, r - rad, t); addArc(r - rad, t + rad, -90f)
        addLine(r, t + rad, r, b - rad); addArc(r - rad, b - rad, 0f)
        addLine(r - rad, b, l + rad, b); addArc(l + rad, b - rad, 90f)
        addLine(l, b - rad, l, t + rad); addArc(l + rad, t + rad, 180f)
        if (pts.size < 4) return

        val cum = FloatArray(pts.size + 1)
        for (i in pts.indices) {
            val a = pts[i]
            val bb = pts[(i + 1) % pts.size]
            cum[i + 1] = cum[i] + hypot((bb.first - a.first).toDouble(), (bb.second - a.second).toDouble()).toFloat()
        }
        val totalLen = cum[cum.size - 1]
        fun pointAt(dIn: Float): Pair<Float, Float> {
            var d = dIn % totalLen
            if (d < 0) d += totalLen
            var idx = 0
            while (idx < pts.size - 1 && cum[idx + 1] < d) idx++
            val a = pts[idx]
            val bb = pts[(idx + 1) % pts.size]
            val seg = (cum[idx + 1] - cum[idx]).coerceAtLeast(0.001f)
            val f = ((d - cum[idx]) / seg).coerceIn(0f, 1f)
            return (a.first + (bb.first - a.first) * f) to (a.second + (bb.second - a.second) * f)
        }
        // Start the lap at the loop point nearest Kai's current position.
        var startDist = 0f
        var bestD = Double.MAX_VALUE
        for (i in pts.indices) {
            val dd = hypot((pts[i].first - params.x).toDouble(), (pts[i].second - params.y).toDouble())
            if (dd < bestD) {
                bestD = dd
                startDist = cum[i]
            }
        }

        val avgSpeedDp = 255.0
        val durationMs = ((totalLen / (avgSpeedDp * density)) * 1000.0).toLong().coerceIn(2800L, 5200L)
        runJs("window.setState('zoomies'); window.setSpeed(170); window.playKaiSound('bark_excited');")

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                val u = va.animatedValue as Float
                val eased = u * u * (3f - 2f * u) // smoothstep burst + skid
                val dNow = startDist + eased * totalLen
                val (x2, y2) = pointAt(dNow)
                val (x3, y3) = pointAt(dNow + 3f)
                params.x = x2.toInt()
                params.y = y2.toInt()
                safeUpdateLayout()
                val deasedDu = 6f * u * (1f - u)
                val speedDp = (totalLen / density) * deasedDu / (durationMs / 1000f)
                syncGaitToJs(speedDp, x3 - x2, y3 - y2)
            }
        }
        zoomiesAnim = anim
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (zoomiesAnim === animation) zoomiesAnim = null
                if (zoomies && token == behaviorToken) {
                    zoomies = false
                    syncGaitStop()
                    val now = System.currentTimeMillis()
                    lastTouchAt = now
                    setBehavior("idle", "Idle")
                    runJs("window.setFacing(0);")
                    nextIdleDecisionAt = now + 4500 + random.nextInt(2500)
                }
            }
        })
        anim.start()
    }

    private fun startListening() {
        behaviorToken++
        zoomies = false
        zoomiesAnim?.cancel()
        zoomiesAnim = null
        moveAnim?.cancel()
        moveAnim = null
        nextIdleDecisionAt = Long.MAX_VALUE
        listening = true
        thinking = false
        behavior = "listening"
        currentActivity = "Listening..."
        runJs("window.setFacing(0); window.setState('head_tilt'); window.playKaiSound('bark_excited');")
        showBubble("Listening...")
        pushStatus()

        mainHandler.post {
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle?) {
                        listening = false
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                        if (!spoken.isNullOrBlank()) {
                            handleQuery(spoken)
                        } else {
                            lastTouchAt = System.currentTimeMillis()
                            nextIdleDecisionAt = lastTouchAt + 7000
                            behavior = "idle"
                            currentActivity = "Idle"
                            runJs("window.setState('idle'); window.setSpeed(0);")
                            pushStatus()
                        }
                    }
                    override fun onError(error: Int) {
                        listening = false
                        thinking = false
                        val now = System.currentTimeMillis()
                        lastTouchAt = now
                        nextIdleDecisionAt = now + 7000
                        behavior = "idle"
                        currentActivity = "Idle"
                        runJs("window.setState('happy_greeting'); window.setSpeed(0);")
                        pushStatus()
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
        thinking = true
        behavior = "thinking"
        currentActivity = "Thinking..."
        pushStatus()
        showBubble("...")
        // Tools (gestures, screenshot, confirmation prompt) must never run
        // on the main thread, so all command work happens in the background.
        Thread { mainHandler.post { respond(computeReply(text)) } }.start()
    }

    /** Sidebar device-control buttons reuse the exact voice pipeline. */
    private fun voiceTextCommand(phrase: String) {
        thinking = true
        behavior = "thinking"
        currentActivity = "Working..."
        pushStatus()
        showBubble("...")
        Thread { mainHandler.post { respond(computeReply(phrase)) } }.start()
    }

    /** Background thread: offline commands when no key, else the Gemini agent loop. */
    private fun computeReply(text: String): DeviceTools.KaiReply {
        val key = getSharedPreferences("kai_prefs", MODE_PRIVATE).getString("gemini_key", "") ?: ""
        val tools = DeviceTools(this)
        if (key.isBlank()) {
            return tools.runLocalCommand(text)
                ?: DeviceTools.KaiReply(
                    "head_tilt",
                    "I can do basic commands offline. Add a free Gemini key in the Kai app for smart replies — or say \"tap ...\", \"scroll down\", \"type ...\"."
                )
        }
        var reply = try {
            tools.askGemini(key, text)
        } catch (e: Exception) {
            DeviceTools.KaiReply("head_tilt", "Something went wrong. Check your Gemini key in the Kai app.")
        }
        // If Gemini is unreachable/offline, still handle basic commands locally.
        // (A "Done! (lost connection mid-task)" reply is NOT in this list, so
        // completed multi-step actions are never accidentally re-run.)
        val unreachable = reply.text.startsWith("I couldn't reach") ||
            reply.text.startsWith("Could not reach") ||
            reply.text.startsWith("Something went wrong")
        if (unreachable) {
            val offline = tools.runLocalCommand(text)
            if (offline != null) reply = offline
        }
        return reply
    }

    private fun respond(reply: DeviceTools.KaiReply) {
        thinking = false
        val now = System.currentTimeMillis()
        lastTouchAt = now
        nextIdleDecisionAt = now + 8000
        val allowedMoods = setOf(
            "happy_greeting", "tippy_taps", "zoomies", "bark", "walk", "sit", "nap",
            "stretch", "shake", "sniff_ground", "sniff_walk", "head_tilt", "play_bow",
            "airplane_ears", "alert", "idle"
        )
        val mood = if (reply.mood in allowedMoods) reply.mood else "idle"
        if (mood == "zoomies") {
            triggerScreenZoomies()
        } else {
            behavior = "idle"
            currentActivity = "Idle"
            runJs("window.setState('$mood'); window.setSpeed(0); window.playKaiSound('${soundForMood(mood)}');")
            pushStatus()
        }
        showBubble(reply.text)
        mainHandler.postDelayed({ if (behavior == "idle" && !thinking && !listening) runJs("window.setState('idle'); window.setSpeed(0);") }, 5000)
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
        try {
            wm.updateViewLayout(container, params)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        if (instance === this) instance = null
        KaiAccessibilityService.confirmHandler = null
        confirmTimeout?.let { mainHandler.removeCallbacks(it) }
        confirmTimeout = null
        dismissConfirm()
        confirmLatch?.countDown()
        confirmLatch = null
        mainHandler.removeCallbacksAndMessages(null)
        moveAnim?.cancel()
        zoomiesAnim?.cancel()
        sidebarAnim?.cancel()
        try {
            sidebarWeb?.let { if (it.parent != null) wm.removeView(it) }
        } catch (_: Exception) {}
        try {
            wm.removeView(container)
        } catch (_: Exception) {}
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
