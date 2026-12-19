package ir.shahbarg.pasur

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse

import androidx.webkit.WebViewAssetLoader
import android.widget.TextView

import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.chaquo.python.PyObject

import org.json.JSONObject

import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var webView: WebView

    private lateinit var engine: PyObject

    private val worker =
        Executors.newSingleThreadExecutor()

    private var destroyed = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(
        savedInstanceState: Bundle?
    ) {

        super.onCreate(savedInstanceState)

        Thread.setDefaultUncaughtExceptionHandler { _, error ->
            runOnUiThread {
                if (!destroyed) {
                    showError(error)
                }
            }
        }

        enterFullscreen()

        val loading = TextView(this)

        loading.text = "♛\n\nشاه‌برگ\n\nدر حال آماده‌سازی بازی..."

        loading.textSize = 24f

        loading.gravity = android.view.Gravity.CENTER

        loading.setTextColor(
            Color.parseColor("#EAC477")
        )

        loading.setBackgroundColor(
            Color.parseColor("#061710")
        )

        setContentView(loading)

        webView = WebView(this)

        webView.setBackgroundColor(
            Color.parseColor("#061710")
        )

        webView.settings.apply {

            javaScriptEnabled = true

            domStorageEnabled = true

            allowFileAccess = false

            allowContentAccess = false

            blockNetworkLoads = false

            setSupportZoom(false)

            builtInZoomControls = false

            displayZoomControls = false

            mediaPlaybackRequiresUserGesture = true
        }

        webView.overScrollMode =
            View.OVER_SCROLL_NEVER

        webView.isVerticalScrollBarEnabled = false

        webView.isHorizontalScrollBarEnabled = false

        webView.webChromeClient =
            WebChromeClient()

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler(
                "/assets/",
                WebViewAssetLoader.AssetsPathHandler(this)
            )
            .build()

        webView.webViewClient =
            object : WebViewClient() {

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {

                    return assetLoader
                        .shouldInterceptRequest(request.url)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {

                    return request.url.host !=
                        "appassets.androidplatform.net"
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {

                    if (request.isForMainFrame) {

                        showError(
                            RuntimeException(
                                "WebView error " +
                                error.errorCode + ": " +
                                error.description +
                                " (" + request.url + ")"
                            )
                        )
                    }
                }
            }

        worker.execute {

            try {

                if (!Python.isStarted()) {

                    Python.start(
                        AndroidPlatform(
                            applicationContext
                        )
                    )
                }

                val python = Python.getInstance()

                engine = python.getModule(
                    "mobile_bridge"
                )

                engine.callAttr(
                    "initialize",
                    filesDir.absolutePath
                )

                runOnUiThread {

                    if (destroyed) {
                        return@runOnUiThread
                    }

                    webView.addJavascriptInterface(
                        GameBridge(),
                        "ShahBargAndroid"
                    )

                    setContentView(webView)

                    webView.loadUrl("https://appassets.androidplatform.net/assets/index.html")

                    enterFullscreen()
                }

            } catch (error: Throwable) {

                runOnUiThread {

                    if (!destroyed) {

                        showError(error)
                    }
                }
            }
        }
    }

    inner class GameBridge {

        @JavascriptInterface
        fun request(
            id: Int,
            raw: String
        ) {

            if (raw.length > 16000) {
                return
            }

            worker.execute {

                val response = try {

                    engine.callAttr(
                        "request",
                        raw
                    ).toString()

                } catch (error: Throwable) {

                    JSONObject()
                        .put(
                            "error",
                            "خطای موتور بازی"
                        )
                        .toString()
                }

                val encoded =
                    JSONObject.quote(response)

                runOnUiThread {

                    if (!destroyed) {

                        webView.evaluateJavascript(
                            "window.shahResponse(" +
                                id +
                                "," +
                                encoded +
                                ");",
                            null
                        )
                    }
                }
            }
        }

        @JavascriptInterface
        fun vibrate(milliseconds: Int) {

            val duration =
                milliseconds.coerceIn(1, 150)

            @Suppress("DEPRECATION")
            val vibrator =
                getSystemService(
                    VIBRATOR_SERVICE
                ) as Vibrator

            if (vibrator.hasVibrator()) {

                vibrator.vibrate(
                    VibrationEffect.createOneShot(
                        duration.toLong(),
                        VibrationEffect.DEFAULT_AMPLITUDE
                    )
                )
            }
        }
    }

    private fun showError(error: Throwable) {

        val trace = android.util.Log.getStackTraceString(error)

        val view = TextView(this)

        view.text = "خطا در اجرای بازی\n\n" +
            error.javaClass.name + "\n" +
            (error.message ?: "") + "\n\n" + trace

        view.textSize = 13f

        view.setTextColor(Color.parseColor("#EAC477"))

        view.setBackgroundColor(Color.parseColor("#061710"))

        view.setPadding(32, 48, 32, 48)

        view.movementMethod =
            android.text.method.ScrollingMovementMethod()

        setContentView(view)
    }

    private fun enterFullscreen() {

        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.R
        ) {

            window.insetsController?.apply {

                hide(
                    WindowInsets.Type.systemBars()
                )

                systemBarsBehavior =
                    WindowInsetsController
                        .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }

        } else {

            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            )
        }
    }

    override fun onWindowFocusChanged(
        hasFocus: Boolean
    ) {

        super.onWindowFocusChanged(hasFocus)

        if (hasFocus) {
            enterFullscreen()
        }
    }

    @Deprecated("Android back navigation")
    override fun onBackPressed() {

        if (!::webView.isInitialized) {

            finish()

            return
        }

        webView.evaluateJavascript(
            """
            (function(){

                const modal = Array.from(
                    document.querySelectorAll('.overlay')
                ).find(el => !el.hidden);

                if(modal && modal.id !== 'result'){

                    modal.hidden = true;

                    return 'handled';
                }

                if(
                    typeof room !== 'undefined'
                    && room
                    && typeof leave === 'function'
                ){

                    leave();

                    return 'handled';
                }

                return 'exit';

            })()
            """.trimIndent()
        ) { result ->

            if (result != "\"handled\"") {

                finish()
            }
        }
    }

    override fun onDestroy() {

        destroyed = true

        if (::webView.isInitialized) {

            webView.removeJavascriptInterface(
                "ShahBargAndroid"
            )

            webView.destroy()
        }

        worker.shutdown()

        super.onDestroy()
    }
}
