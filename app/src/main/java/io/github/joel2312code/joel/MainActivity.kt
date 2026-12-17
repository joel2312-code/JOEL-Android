package io.github.joel2312code.joel

import android.annotation.SuppressLint
import android.app.Activity
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * JOEL for Android: one full-screen WebView showing the bundled page (assets/index.html), which draws the arc
 * reactor and the companion screens. Everything that needs the phone itself (talking to the PC, the QR scanner,
 * the microphone, the phone's voice, vibration) goes through [JoelBridge].
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var bridge: JoelBridge

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goEdgeToEdge()

        if (0 != applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) WebView.setWebContentsDebuggingEnabled(true)
        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#0b0a17"))
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true          // the page keeps its own settings (tab, read-aloud) in localStorage
            allowContentAccess = false
            setSupportZoom(false)
            textZoom = 100                    // the layout is sized for 100%
        }
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            // The page never navigates; anything that tries to (a link in a reply) is ignored.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                !request.url.toString().startsWith("file:///android_asset/")
        }
        bridge = JoelBridge(this, web)
        web.addJavascriptInterface(bridge, "JoelNative")
        setContentView(web)
        web.setOnApplyWindowInsetsListener { v, insets -> sendInsets(insets); v.onApplyWindowInsets(insets); insets }
        web.loadUrl("file:///android_asset/index.html")
    }

    /** Draw behind the status and navigation bars; the page pads itself using the sizes we send it. */
    @Suppress("DEPRECATION")
    private fun goEdgeToEdge() {
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
    }

    @Suppress("DEPRECATION")
    private fun sendInsets(insets: WindowInsets) {
        val top: Int
        val bottom: Int
        var ime = 0
        if (Build.VERSION.SDK_INT >= 30) {
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            top = bars.top
            bottom = bars.bottom
            if (insets.isVisible(WindowInsets.Type.ime())) ime = insets.getInsets(WindowInsets.Type.ime()).bottom
        } else {
            top = insets.systemWindowInsetTop
            val b = insets.systemWindowInsetBottom
            // before Android 11 the keyboard shows up as a tall bottom inset
            if (b > resources.displayMetrics.heightPixels / 5) { ime = b; bottom = 0 } else bottom = b
        }
        val d = resources.displayMetrics.density
        bridge.js("window.JOEL && JOEL.insets(${(top / d).toInt()},${(bottom / d).toInt()},${(ime / d).toInt()})")
    }

    fun requestInsets() = web.post { web.requestApplyInsets() }

    @Deprecated("Still the simplest way to hear the back button on every Android version")
    override fun onBackPressed() {
        web.evaluateJavascript("window.JOEL && JOEL.back()") { handled ->
            if (handled != "true") finish()
        }
    }

    override fun onPause() {
        bridge.js("window.JOEL && JOEL.paused(true)")
        bridge.onPause()
        web.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
        bridge.js("window.JOEL && JOEL.paused(false)")
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == JoelBridge.MIC_REQUEST) {
            bridge.onMicPermission(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        }
    }

    override fun onDestroy() {
        bridge.shutdown()
        web.destroy()
        super.onDestroy()
    }
}
