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
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot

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

    private val behaviorRunnable = object : Runnable {
        override fun run() {
            mainHandler.postDelayed(this, 450)
            tickBehavior()
        }
    }

    override fun onCreate() {
        super.onCreate()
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
        val js = "window.updateSidebarStatus && window.updateSidebarStatus(" +
            JSONObject.quote(currentActivity) + "," + JSONObject.quote(behavior) + ")"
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
        runJs("window.setFacing(0); window.setState('happy_greeting'); window.playKaiSound('whine_happy'); window.setSpeed(0);")
        showBubble("*happy tail wags*")
        behaviorUntil = now + 3200
        pushStatus()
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

    private fun setSpeed(dpPerSec: Double) {
        runJs("window.setSpeed($dpPerSec);")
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
        val curX = params.x
        val curY = params.y

        var tx = curX
        var ty = curY
        val minDist = 90 * density
        val maxDist = 420 * density
        for (i in 0 until 12) {
            val cx = minX + random.nextInt((maxX - minX).coerceAtLeast(0) + 1)
            val cy = minY + random.nextInt((maxY - minY).coerceAtLeast(0) + 1)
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
        val speedDpPerSec = if (sniffMode) 36.0 else 90.0
        val moveDuration = ((dist / (speedDpPerSec * density)) * 1000.0).toLong().coerceIn(900L, 7000L)

        val token = ++behaviorToken
        moveAnim?.cancel()
        moveAnim = null
        behavior = if (sniffMode) "sniff_walk" else "walk"
        currentActivity = if (sniffMode) "Sniffing around" else "Going for a stroll"
        runJs("window.setState('$behavior');")
        setSpeed(speedDpPerSec)
        if (abs(dx) > (18 * density)) {
            runJs("window.setFacing(" + (if (dx > 0) 1 else -1) + ");")
        }
        pushStatus()
        if (sniffMode) playSound("sniff")

        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = moveDuration
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                val f = va.animatedValue as Float
                params.x = (curX + dx * f).toInt()
                params.y = (curY + dy * f).toInt()
                safeUpdateLayout()
            }
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (token != behaviorToken) return
                moveAnim = null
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
        "tippy_taps", "zoomies" -> "bark_excited"
        "head_tilt" -> "huff_sass"
        "idle" -> "pant_soft"
        else -> "bark_excited"
    }

    private fun triggerScreenZoomies() {
        val token = ++behaviorToken
        moveAnim?.cancel()
        moveAnim = null
        listening = false
        thinking = false
        zoomies = true
        behavior = "zoomies"
        currentActivity = "Zoomies!"
        pushStatus()

        val startX = params.x
        val maxX = wanderMaxX().coerceAtLeast((20 * density).toInt())
        val leftX = (20 * density).toInt()

        runJs("window.setFacing(1); window.setState('zoomies'); window.setSpeed(170); window.playKaiSound('bark_excited');")

        val anim = ValueAnimator.ofInt(startX, maxX, leftX, startX).apply {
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
        zoomiesAnim = anim
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (zoomiesAnim === animation) zoomiesAnim = null
                if (zoomies && token == behaviorToken) {
                    zoomies = false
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
        thinking = true
        behavior = "thinking"
        currentActivity = "Thinking..."
        pushStatus()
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
        thinking = false
        val now = System.currentTimeMillis()
        lastTouchAt = now
        nextIdleDecisionAt = now + 8000
        if (reply.mood == "zoomies") {
            triggerScreenZoomies()
        } else {
            behavior = "idle"
            currentActivity = "Idle"
            runJs("window.setState('${reply.mood}'); window.setSpeed(0); window.playKaiSound('${soundForMood(reply.mood)}');")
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
