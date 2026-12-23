package com.dummy.home

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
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
    @Volatile private var lastBeat = 0L
    // the page says "alive" every 10 s; if it goes quiet for 90 s (frozen), it is reloaded
    private val watchdog = object : Runnable {
        override fun run() {
            if (lastBeat > 0 && System.currentTimeMillis() - lastBeat > 90_000) { lastBeat = 0; try { web.reload() } catch (e: Exception) { } }
            web.postDelayed(this, 30_000)
        }
    }
    private lateinit var speaker: Speaker
    private lateinit var ear: Ear
    private var askedRestore = false
    private val restoreCode = 4712

    companion object {
        // true while the app is on screen. Her text only floats when it is not.
        @Volatile var visible = false
        // the running screen, so alarms, alerts and calls can talk to her page
        @Volatile var instance: MainActivity? = null
    }

    fun pageAlive(): Boolean = pageReady
    // her floating orb and words show only over OTHER apps; never over her own call screen
    private fun floatOk() = !visible && RingActivity.live == null
    fun keepListening() { runOnUiThread { try { ear.wakeUp() } catch (e: Exception) { } } }
    fun speakingNow(): Boolean = try { speaker.busy } catch (e: Exception) { false }
    fun interrupt() { runOnUiThread { try { ear.interrupt() } catch (e: Exception) { try { speaker.stop() } catch (x: Exception) { } } } }
    fun leave() { runOnUiThread { try { moveTaskToBack(true) } catch (e: Exception) { } } }
    fun runJs(js: String) { runOnUiThread { if (pageReady) web.evaluateJavascript(js, null) } }

    // lets the page hand her newest text to the floating bubble
    inner class Bridge {
        @JavascriptInterface
        fun say(text: String, mood: String) {
            RingActivity.live?.caption(text)
            if (floatOk()) OverlayService.instance?.show(text, mood)
        }

        @JavascriptInterface fun speak(text: String) { ear.onJsSpoke(); speaker.speak(text) }
        @JavascriptInterface fun speakBegin() { ear.onJsSpoke(); speaker.begin() }
        @JavascriptInterface fun speakPart(text: String) { ear.onJsSpoke(); speaker.part(text) }
        @JavascriptInterface fun ack(ts: Double): Boolean = ear.ack(ts.toLong())
        @JavascriptInterface fun setBrain(t: String) { getSharedPreferences("dummy", MODE_PRIVATE).edit().putString("brain", t.take(7000)).apply() }
        @JavascriptInterface fun speakEnd() { speaker.end() }
        @JavascriptInterface fun filler(kind: String) { ear.onJsSpoke(); speaker.filler(kind) }
        @JavascriptInterface fun prepFiller() { speaker.prepFiller() }
        @JavascriptInterface fun takeCalls(): String { val p = getSharedPreferences("dummy", MODE_PRIVATE); val t = p.getString("callEvents", "[]") ?: "[]"; p.edit().putString("callEvents", "[]").apply(); return t }
        @JavascriptInterface fun stopSpeak() { speaker.stop() }
        @JavascriptInterface fun partSync(): Boolean = true
        @JavascriptInterface fun voiceOn(): Boolean = speaker.on
        @JavascriptInterface fun setVoice(on: Boolean) { speaker.on = on }
        // ---- her phone powers ----
        @JavascriptInterface fun addAlarm(at: String, title: String, text: String, repeat: String, kind: String, fixedId: String): String =
            try { Powers.add(applicationContext, at.toLong(), title, text, repeat, kind, fixedId.toLongOrNull() ?: 0L).toString() } catch (e: Exception) { "" }
        @JavascriptInterface fun cancelAlarm(id: String) { try { Powers.cancel(applicationContext, id.toLong()) } catch (e: Exception) { } }
        @JavascriptInterface fun cancelAllAlarms() { Powers.cancelAll(applicationContext) }
        @JavascriptInterface fun alarms(): String = Powers.list(applicationContext)
        @JavascriptInterface fun setAvatar(b64: String) { try { java.io.File(filesDir, "avatar.jpg").writeBytes(android.util.Base64.decode(b64, android.util.Base64.DEFAULT)) } catch (e: Exception) { } }
        @JavascriptInterface fun chatNotify(text: String) { NotifChat.post(applicationContext, text) }
        // exchanges that happened in notifications while the page was closed
        @JavascriptInterface fun takeTurns(): String { val p = getSharedPreferences("dummy", MODE_PRIVATE); val t = p.getString("nturns", "[]") ?: "[]"; p.edit().putString("nturns", "[]").apply(); return t }
        // her eyes and hands (only in apps you allowed; the phone checks every action itself)
        @JavascriptInterface fun screenOn(): Boolean = ScreenService.enabled()
        @JavascriptInterface fun openScreenAccess() { runOnUiThread { try { startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { } } }
        @JavascriptInterface fun screenApps(): String = getSharedPreferences("dummy", MODE_PRIVATE).getString("screenApps", "[]") ?: "[]"
        @JavascriptInterface fun setScreenApps(json: String) { getSharedPreferences("dummy", MODE_PRIVATE).edit().putString("screenApps", json).apply() }
        @JavascriptInterface fun screenDump(): String = ScreenService.dump(applicationContext)
        @JavascriptInterface fun screenDo(spec: String): String = ScreenService.act(applicationContext, spec)
        @JavascriptInterface fun launchables(): String {
            val pm = packageManager; val arr = org.json.JSONArray()
            val i = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            for (ri in pm.queryIntentActivities(i, 0)) arr.put(org.json.JSONObject().put("n", ri.loadLabel(pm).toString()).put("p", ri.activityInfo.packageName))
            return arr.toString()
        }
        @JavascriptInterface fun beat() { lastBeat = System.currentTimeMillis() }
        @JavascriptInterface fun hasPin(): Boolean = PinGate.has(applicationContext)
        @JavascriptInterface fun setPin(old: String, new: String): String = PinGate.set(applicationContext, old, new)
        @JavascriptInterface fun askPin(why: String) { runOnUiThread { startActivity(android.content.Intent(this@MainActivity, PinActivity::class.java).putExtra("why", why).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        @JavascriptInterface fun dataUsage(): String = PinGate.data(applicationContext)
        @JavascriptInterface fun ring(reason: String) { Powers.ring(applicationContext, reason) }
        @JavascriptInterface fun openApp(name: String): String = Powers.openApp(applicationContext, name)
        @JavascriptInterface fun calAdd(title: String, startMs: Double, durMin: Int, remindMin: Int): String = Powers.addEvent(applicationContext, title, startMs.toLong(), durMin, remindMin)
        @JavascriptInterface fun geoStart() { runOnUiThread { geo?.resume(); OverlayService.instance?.refreshType() } }
        @JavascriptInterface fun myLocation(): String = Powers.location(applicationContext)
        @JavascriptInterface fun lockOn(): Boolean = getSharedPreferences("dummy", MODE_PRIVATE).getBoolean("lockApp", false)
        @JavascriptInterface fun setLock(on: Boolean) { getSharedPreferences("dummy", MODE_PRIVATE).edit().putBoolean("lockApp", on && PinGate.has(applicationContext)).apply() }
        @JavascriptInterface fun endCall() { RingActivity.live?.let { r -> r.runOnUiThread { r.hangUp() } } }
        @JavascriptInterface fun leaveApp() { runOnUiThread { try { moveTaskToBack(true) } catch (e: Exception) { } } }
        @JavascriptInterface fun musicList(q: String): String = Music.list(applicationContext, q)
        @JavascriptInterface fun musicPlay(q: String): String = Music.play(applicationContext, q)
        @JavascriptInterface fun musicDo(cmd: String): Boolean = Music.control(applicationContext, cmd)
        @JavascriptInterface fun musicNow(): String = Music.now(applicationContext)
        @JavascriptInterface fun askMusic() { runOnUiThread { try {
            val pr = getSharedPreferences("dummy", MODE_PRIVATE)
            // asked before and Android will not show the box again: open this app's settings page so he can switch it on
            if (pr.getBoolean("askedMusic", false) && !shouldShowRequestPermissionRationale(Music.permission())) {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            } else { pr.edit().putBoolean("askedMusic", true).apply(); requestPermissions(arrayOf(Music.permission()), 12) }
        } catch (e: Exception) { } } }
        @JavascriptInterface fun torch(on: Boolean): Boolean = Powers.torch(applicationContext, on)
        @JavascriptInterface fun volume(mode: String, value: Int): Int = Powers.volume(applicationContext, mode, value)
        @JavascriptInterface fun dnd(on: Boolean): String = Powers.dnd(applicationContext, on)
        @JavascriptInterface fun battery(): String = Powers.battery(applicationContext).toString()
        @JavascriptInterface fun usage(): String = if (Powers.hasUsage(applicationContext)) Powers.usageToday(applicationContext).toString() else ""
        @JavascriptInterface fun setData(kind: String, on: Boolean) { runOnUiThread { Powers.setData(applicationContext, kind, on) { msg -> speaker.speak(msg, force = true) } } }
        @JavascriptInterface fun calendar(): String = Powers.calendar(applicationContext).toString()
        @JavascriptInterface fun calRange(from: Long, to: Long): String = Powers.calendarRange(applicationContext, from, to).toString()
        @JavascriptInterface fun calDel(id: Long): String = Powers.deleteEvent(applicationContext, id)
        @JavascriptInterface fun calEdit(id: Long, title: String, startMs: Long, durMin: Int): String = Powers.updateEvent(applicationContext, id, title, startMs, durMin)
        @JavascriptInterface fun screenNow(): String = if (Powers.hasUsage(applicationContext)) try { Powers.screenNow(applicationContext).toString() } catch (e: Exception) { "" } else ""
        @JavascriptInterface fun usageDays(days: Int): String = if (Powers.hasUsage(applicationContext)) Powers.usageDays(applicationContext, days.coerceIn(1, 14)).toString() else ""
        @JavascriptInterface fun notifs(): String = NotifListener.latest()
        @JavascriptInterface fun access(): String = Powers.access(applicationContext).toString()
        @JavascriptInterface fun openAccess(which: String) { runOnUiThread { Powers.openAccess(this@MainActivity, which) } }
        @JavascriptInterface fun getFlag(name: String, def: Boolean): Boolean = Powers.flag(applicationContext, name, def)
        @JavascriptInterface fun setFlag(name: String, on: Boolean) { Powers.setFlag(applicationContext, name, on) }
        @JavascriptInterface fun wakeEars() { runOnUiThread { ear.wakeUp() } }
        // her ears
        @JavascriptInterface fun setWake(on: Boolean) { runOnUiThread { ear.setWake(on) } }
        @JavascriptInterface fun wakeOn(): Boolean = ear.wakeOn
        // calls other AI providers from the phone itself (no browser limits). The answer comes back to dummyNet(id, status, text).
        @JavascriptInterface fun netPost(id: Int, url: String, headers: String, body: String) {
            Thread {
                var status = 0; var text = ""; val hdr = org.json.JSONObject()
                try {
                    val h = org.json.JSONObject(headers)
                    val rb = okhttp3.Request.Builder().url(url)
                    for (key in h.keys()) rb.header(key, h.getString(key))
                    val req = rb.post(body.toRequestBody("application/json".toMediaType())).build()
                    val c = okhttp3.OkHttpClient.Builder().callTimeout(90, java.util.concurrent.TimeUnit.SECONDS).build()
                    c.newCall(req).execute().use { res -> status = res.code; text = res.body?.string() ?: ""; for (n in res.headers.names()) if (n.lowercase().startsWith("x-ratelimit") || n.lowercase() == "retry-after") hdr.put(n.lowercase(), res.header(n)) }
                } catch (e: Exception) { status = 0; text = e.message ?: "network problem" }
                runOnUiThread { web.evaluateJavascript("window.dummyNet&&dummyNet(" + id + "," + status + "," + org.json.JSONObject.quote(text) + "," + org.json.JSONObject.quote(hdr.toString()) + ")", null) }
            }.start()
        }
        // tests one Groq key for hearing; the answer comes back to dummyKeyTest(index, text)
        @JavascriptInterface fun testWhisper(i: Int, key: String) {
            Thread {
                val r = ear.testKey(key.trim())
                runOnUiThread { web.evaluateJavascript("window.dummyKeyTest&&dummyKeyTest(" + i + "," + org.json.JSONObject.quote(r) + ")", null) }
            }.start()
        }
        @JavascriptInterface fun setKey(k: String) { getSharedPreferences("dummy", MODE_PRIVATE).edit().putString("groqKey", k).apply() }
        @JavascriptInterface fun turnDone(rest: Boolean) { runOnUiThread { ear.turnDone(rest) } }

        @JavascriptInterface fun voices(): String = speaker.listJson()
        @JavascriptInterface fun voiceId(): String = speaker.voiceId
        @JavascriptInterface fun pickVoice(id: String) { speaker.pick(id) }
        @JavascriptInterface fun voiceNote(): String = speaker.note
        @JavascriptInterface fun fishState(): String = "{\"has\":" + speaker.fishKey().isNotEmpty() + ",\"on\":" + speaker.fishOn + ",\"voice\":\"" + speaker.fishVoice().replace("\"", "") + "\"}"
        @JavascriptInterface fun fishSave(key: String, voice: String) { speaker.fishSave(key, voice) }
        @JavascriptInterface fun fishOn(on: Boolean) { speaker.fishOn = on }
        @JavascriptInterface fun fishClear() { speaker.fishClear() }
        @JavascriptInterface fun fishTry() { speaker.speak("Hi, this is my Fish voice. (softly) Can you hear the difference? (laughs) I hope so.", force = true) }

        // her memory, saved to Downloads after every change
        @JavascriptInterface fun backup(json: String) {
            val app = applicationContext
            Thread { Backup.write(app, json) }.start()
        }

        // she woke up with nothing: offer the backup file
        @JavascriptInterface fun woke(empty: Boolean) {
            if (!empty || askedRestore) return
            askedRestore = true
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("She woke up with no memory")
                    .setMessage("Restore her from your backup file? Pick DUMMY-memory.json from your Downloads folder.")
                    .setPositiveButton("Restore") { _, _ ->
                        startActivityForResult(
                            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                            restoreCode
                        )
                    }
                    .setNegativeButton("Not now", null)
                    .show()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private var geo: Geo? = null
    override fun onResume() { super.onResume(); geo?.resume() }
    override fun onPause() { geo?.pause(); super.onPause() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this
        Powers.channels(this)
        Powers.rearm(this)
        geo = Geo(applicationContext) { runJs(it) }

        val loader = PageUpdate.loader(this)

        web = WebView(this)
        web.setBackgroundColor(0xFF020407.toInt())
        // keep her brain (the page) at full priority even when the screen is off
        try { web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) } catch (e: Exception) { }
        setContentView(web)

        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        speaker = Speaker(this) { talking ->
            runOnUiThread {
                web.evaluateJavascript("window.dummyTalk&&dummyTalk(" + talking + ")", null)
                RingActivity.live?.status(if (talking) "speaking" else "listening")
                if (floatOk()) OverlayService.instance?.orb(if (talking) "thinking" else "rest")      // "talking" starts with the real sound (onPart)
                if (::ear.isInitialized) { if (talking) ear.onSpeakStart() else ear.onSpeakEnd() }
            }
        }
        speaker.onPart = { text, ms ->
            runOnUiThread {
                web.evaluateJavascript("window.dummyPart&&dummyPart(" + org.json.JSONObject.quote(text) + "," + ms + ")", null)
                if (floatOk()) OverlayService.instance?.orb("talking")
            }
        }
        speaker.onLevel = { lv ->
            runOnUiThread {
                web.evaluateJavascript("window.dummyLevel&&dummyLevel(" + lv + ")", null)
                if (floatOk()) OverlayService.instance?.level(lv)
            }
        }
        ear = Ear(
            this, speaker,
            { state, detail -> runOnUiThread {
                // her orb floats over other apps while you talk to her
                if (floatOk()) when (state) {
                    "hear", "partial" -> OverlayService.instance?.orb("listening")
                    "awake" -> OverlayService.instance?.orb("listening", true)
                    "wake" -> OverlayService.instance?.leave()
                    "ignored" -> OverlayService.instance?.cancelListening()
                    "heard", "process" -> OverlayService.instance?.orb("thinking")
                }
                RingActivity.live?.let { r -> when (state) { "hear", "partial", "awake" -> { r.status("listening"); if (detail.isNotBlank()) r.heard(detail) }; "live" -> { r.status("listening"); r.heard(detail) }; "heard", "process" -> r.status("thinking") } }
                web.evaluateJavascript("window.dummyEar&&dummyEar(" + org.json.JSONObject.quote(state) + "," + org.json.JSONObject.quote(detail) + ")", null) } },
            { text -> runOnUiThread { web.evaluateJavascript("window.dummyHeard&&dummyHeard(" + org.json.JSONObject.quote(text) + "," + ear.sendTs + ")", null) } }
        )
        web.addJavascriptInterface(Bridge(), "DummyApp")

        web.webViewClient = object : WebViewClient() {
            // if the page's process is killed by the system, build a fresh one at once instead of staying blank
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                pageReady = false; lastBeat = 0
                runOnUiThread { recreate() }
                return true
            }
            override fun onPageFinished(view: WebView, url: String) {
                pageReady = true
                deliverReply()
                pendingJs?.let { pendingJs = null; web.evaluateJavascript(it, null) }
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

        web.postDelayed(watchdog, 60_000)
        PageUpdate.check(this) { runOnUiThread { try { web.evaluateJavascript("window.dummyPageUpdated&&dummyPageUpdated()", null) } catch (e: Exception) { } } }
        pendingReply = if (Sec.ok(this, intent)) intent?.getStringExtra("reply") else null
        handleExtras(intent)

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
        if (ear.wakeOn && !ear.hasMic() && !prefs.getBoolean("askedMic", false)) {
            prefs.edit().putBoolean("askedMic", true).apply()
            ear.askMic()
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
        ear.resumeIfWanted()
        try {
            val now = System.currentTimeMillis()
            val away = AppLock.stoppedAt > 0 && now - AppLock.stoppedAt > 30_000
            if (PinGate.has(this) && getSharedPreferences("dummy", MODE_PRIVATE).getBoolean("lockApp", false) && (AppLock.unlockedAt == 0L || away)) startActivity(Intent(this, PinActivity::class.java).putExtra("lock", true))
        } catch (e: Exception) { }
    }

    fun answeredCall(reason: String) { runOnUiThread { try { OverlayService.instance?.hide() } catch (e: Exception) { } }; runJs("window.dummyAnswered&&dummyAnswered(" + org.json.JSONObject.quote(reason) + ")") }

    override fun onStop() {
        visible = false
        AppLock.stoppedAt = System.currentTimeMillis()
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
        pendingReply = if (Sec.ok(this, intent)) intent.getStringExtra("reply") else null
        deliverReply()
        handleExtras(intent)
    }

    // she called and you answered / a morning brief notification was tapped
    private var pendingJs: String? = null
    private fun handleExtras(i: Intent?) {
        if (!Sec.ok(this, i)) { i?.removeExtra("answered"); i?.removeExtra("brief"); i?.removeExtra("reply"); return }
        val a = i?.getStringExtra("answered")
        if (a != null) { i.removeExtra("answered"); pendingJs = "window.dummyAnswered&&dummyAnswered(" + org.json.JSONObject.quote(a) + ")" }
        if (i?.hasExtra("brief") == true) { i.removeExtra("brief"); pendingJs = "window.dummyBrief&&dummyBrief()" }
        val js = pendingJs
        if (js != null && pageReady) { pendingJs = null; web.evaluateJavascript(js, null) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == Ear.MIC_CODE) {
            ear.onPermission(grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED)
            askPermissions()
        } else if (requestCode == 12) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) runJs("window.dummyMusicAllowed&&dummyMusicAllowed()")
            askPermissions()
        } else askPermissions()
        geo?.start(); OverlayService.instance?.refreshType()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == restoreCode) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                try {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
                    if (Backup.isLocked(text)) askBackupPin(text) else web.evaluateJavascript("window.dummyRestore(" + org.json.JSONObject.quote(text) + ")", null)
                } catch (e: Exception) { }
            }
        } else if (requestCode == pickCode) {
            picker?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            picker = null
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    // her backup is locked with your PIN: ask for it, open the file, hand it to the page
    private fun askBackupPin(text: String) {
        val box = android.widget.EditText(this); box.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        AlertDialog.Builder(this).setTitle("Backup is locked").setMessage("Type the PIN you had when it was saved.").setView(box)
            .setPositiveButton("Open") { _, _ ->
                val j = Backup.decrypt(text, box.text.toString())
                if (j == null) { android.widget.Toast.makeText(this, "Wrong PIN, nothing was opened.", android.widget.Toast.LENGTH_LONG).show(); askBackupPin(text) }
                else web.evaluateJavascript("window.dummyRestore(" + org.json.JSONObject.quote(j) + ")", null)
            }.setNegativeButton("Cancel", null).show()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        geo?.stop()
        ear.shutdown()
        speaker.shutdown()
        super.onDestroy()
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
