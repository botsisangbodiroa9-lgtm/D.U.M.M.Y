package com.dummy.home

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader

// Opens her home page (assets/index.html) full screen.
// The page is served from a safe local https address, so her memory
// (localStorage) stays on the phone and survives app restarts.
class MainActivity : Activity() {

    private lateinit var web: WebView
    private var picker: ValueCallback<Array<Uri>>? = null
    private val pickCode = 4711
    private var pendingReply: String? = null
    private var pageReady = false

    companion object {
        // true while the app is on screen. Her text only floats when it is not.
        @Volatile var visible = false
    }

    // lets the page hand her newest text to the floating bubble
    inner class Bridge {
        @JavascriptInterface
        fun say(text: String, mood: String) {
            if (!visible) OverlayService.instance?.show(text, mood)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web = WebView(this)
        web.setBackgroundColor(0xFF020407.toInt())
        setContentView(web)

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        web.addJavascriptInterface(Bridge(), "DummyApp")

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                deliverReply()
            }
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)
        }

        // lets the "+" attach button open the phone's file picker
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                picker?.onReceiveValue(null)
                picker = callback
                return try {
                    startActivityForResult(params.createIntent(), pickCode)
                    true
                } catch (e: Exception) {
                    picker = null
                    false
                }
            }
        }

        pendingReply = intent?.getStringExtra("reply")

        if (savedInstanceState == null) {
            web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
        } else {
            web.restoreState(savedInstanceState)
        }
    }

    // asks once for the two permissions she needs to float over other apps
    private fun askPermissions() {
        val prefs = getSharedPreferences("dummy", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("askedNotif", false)
        ) {
            prefs.edit().putBoolean("askedNotif", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 11)
            return
        }
        if (!OverlayService.canDraw(this) && !prefs.getBoolean("askedOverlay", false)) {
            prefs.edit().putBoolean("askedOverlay", true).apply()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
        OverlayService.instance?.hide()
        askPermissions()
        if (OverlayService.canDraw(this)) OverlayService.start(this)
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    // she tapped-to-reply: put her text in the reply bar
    private fun deliverReply() {
        val t = pendingReply ?: return
        if (!pageReady) return
        pendingReply = null
        web.evaluateJavascript("window.dummyReplyFromOverlay(" + org.json.JSONObject.quote(t) + ")", null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingReply = intent.getStringExtra("reply")
        deliverReply()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        askPermissions()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == pickCode) {
            picker?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            picker = null
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
