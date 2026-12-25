package com.kai.companion

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.*
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import java.util.Locale
import kotlin.math.abs

class BirthdayActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var audioRecord: AudioRecord? = null
    private var isListening = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        
        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            addJavascriptInterface(object {
                @JavascriptInterface
                fun getShibaGang(): String {
                    val names = assets.list("shiba_gang")?.sorted() ?: emptyList<String>()
                    return JSONArray(names).toString()
                }
                @JavascriptInterface
                fun markShown() {
                    MemoryStore.markBirthdayShown(this@BirthdayActivity)
                }
                @JavascriptInterface
                fun getSoundFiles(): String {
                    val audioExt = setOf("wav", "mp3", "m4a", "ogg")
                    val names = assets.list("sounds")?.filter { n ->
                        audioExt.contains(n.substringAfterLast('.', "").lowercase(Locale.US))
                    }?.sorted() ?: emptyList()
                    return JSONArray(names).toString()
                }
            }, "KaiBday")

            val assetLoader = WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this@BirthdayActivity))
                .build()

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    return assetLoader.shouldInterceptRequest(request.url)
                }
            }
        }
        setContentView(webView)
        webView.loadUrl("https://appassets.androidplatform.net/assets/birthday.html")

        startBlowingDetection()
    }

    private fun startBlowingDetection() {
        val bufferSize = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        try {
            audioRecord = AudioRecord(MediaRecorder.AudioSource.MIC, 44100, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize)
            audioRecord?.startRecording()
            isListening = true
            Thread {
                val buffer = ShortArray(bufferSize)
                while (isListening) {
                    val read = audioRecord?.read(buffer, 0, bufferSize) ?: 0
                    if (read > 0) {
                        var sum = 0.0
                        for (i in 0 until read) sum += abs(buffer[i].toInt()).toDouble()
                        val amp = sum / read
                        if (amp > 18000) { // Loud blow
                            runOnUiThread { webView.evaluateJavascript("window.blowOut()", null) }
                            isListening = false
                        }
                    }
                    Thread.sleep(50)
                }
            }.start()
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        super.onDestroy()
        isListening = false
        audioRecord?.stop()
        audioRecord?.release()
    }
}
