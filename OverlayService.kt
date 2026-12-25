package com.dummy.home

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import android.widget.LinearLayout
import android.widget.TextView

// Keeps D.U.M.M.Y awake in the background and floats her latest text
// over other apps. Tap the text to reply. Only her newest text is shown.
class OverlayService : Service() {

    companion object {
        var instance: OverlayService? = null
        private const val CHANNEL = "dummy_awake"
        private const val HIDE_AFTER_MS = 20_000L

        fun start(ctx: Context) {
            if (instance != null) return
            val i = Intent(ctx, OverlayService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun canDraw(ctx: Context): Boolean =
            Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx)
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var box: LinearLayout? = null
    private var web: WebView? = null
    private var label: TextView? = null
    private var attached = false
    private var pageReady = false
    private var curMode = "idle"
    private val hideTask = Runnable { hide() }
    @Volatile private var away = false                       // she was sent away: nothing brings her back except her name
    private val labelTask = Runnable { label?.visibility = View.GONE }
    private var lp: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private var wake: android.os.PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        watchPhone()
        try { wake = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "dummy:ears"); wake?.setReferenceCounted(false); wake?.acquire() } catch (e: Exception) { }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Buddy is awake", NotificationManager.IMPORTANCE_MIN))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val note = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this))
            .setContentTitle("Buddy is awake")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        notification = note
        goForeground()
    }

    private var notification: Notification? = null

    private fun goForeground() {
        val n = notification ?: return
        if (Build.VERSION.SDK_INT >= 34) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            val g = android.content.pm.PackageManager.PERMISSION_GRANTED
            val withPlace = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == g || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == g
            // the location type lets her follow him while another app is in front; Android may refuse it from the background, then she runs without it
            try { startForeground(1, n, if (withPlace) type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else type) } catch (e: Exception) { startForeground(1, n, type) }
        } else {
            startForeground(1, n)
        }
    }

    // called after the microphone is allowed, so she can listen while another app is open
    fun refreshType() { try { goForeground() } catch (e: Exception) { } }

    // ---- she watches the phone for you: battery and endless scrolling ----
    private var alerted15 = false
    private var alerted5 = false
    private val scrolled = HashMap<String, Long>()
    private val batteryWatch = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!Powers.flag(c, "battery", true)) return
            val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(1, i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100))
            val st = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val charging = st == android.os.BatteryManager.BATTERY_STATUS_CHARGING || st == android.os.BatteryManager.BATTERY_STATUS_FULL
            if (charging || level > 20) { alerted15 = false; alerted5 = false; return }
            if (level <= 5 && !alerted5) { alerted5 = true; alerted15 = true; Powers.alert(c, "Your battery is at $level percent. Please charge me, I am about to go dark.", "Battery very low") }
            else if (level <= 15 && !alerted15) { alerted15 = true; Powers.alert(c, "Your battery is at $level percent. Put your phone on charge soon.", "Battery low") }
        }
    }
    private val scrollTask = object : Runnable {
        override fun run() {
            try {
                if (Powers.flag(this@OverlayService, "scroll", true) && Powers.hasUsage(this@OverlayService)) {
                    val s = Powers.scrolling(this@OverlayService, 30)
                    if (s != null) {
                        val pkg = s.getString("pkg")
                        if (System.currentTimeMillis() - (scrolled[pkg] ?: 0L) > 40 * 60_000L) {
                            scrolled[pkg] = System.currentTimeMillis()
                            Powers.alert(this@OverlayService, "You have been on " + s.getString("app") + " for about " + s.getLong("min") + " minutes. Maybe put the phone down for a bit?", "Time to stop scrolling")
                        }
                    }
                }
            } catch (e: Exception) { }
            main.postDelayed(this, 3 * 60_000L)
        }
    }
    private fun watchPhone() {
        try { registerReceiver(batteryWatch, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) } catch (e: Exception) { }
        main.postDelayed(scrollTask, 60_000L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---- her message card: appears over any app, with a reply box and a Send button ----
    private var card: View? = null
    private var cardP: WindowManager.LayoutParams? = null
    private var cardText: TextView? = null
    private val cardGone = Runnable { hideCard() }

    fun hideCard() { main.post { main.removeCallbacks(cardGone); card?.let { try { wm.removeView(it) } catch (e: Exception) { } }; card = null } }

    fun showCard(text: String) {
        main.post {
            if (!canDraw(this) || inHerApp()) return@post
            main.removeCallbacks(cardGone); main.postDelayed(cardGone, 10 * 60_000L)
            val existing = card
            if (existing != null) { cardText?.text = text; return@post }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(14), dp(18), dp(14))
                background = GradientDrawable().apply { setColor(Color.parseColor("#F2081B24")); cornerRadius = dp(26).toFloat(); setStroke(dp(1), Color.parseColor("#4DB8D0")) }
                elevation = dp(10).toFloat()
            }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(TextView(this).apply { this.text = "BUDDY"; setTextColor(Color.parseColor("#7FD6E8")); textSize = 12f; letterSpacing = 0.15f }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(TextView(this).apply { this.text = "✕"; setTextColor(Color.parseColor("#9FD3DC")); textSize = 18f; setPadding(dp(12), 0, 0, 0); setOnClickListener { hideCard() } })
            box.addView(head)
            val msg = TextView(this).apply { this.text = text; setTextColor(Color.parseColor("#E6F7FA")); textSize = 16f; maxLines = 8; setPadding(0, dp(8), 0, dp(10)) }
            cardText = msg; box.addView(msg)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val edit = android.widget.EditText(this).apply {
                hint = "Reply"; setHintTextColor(Color.parseColor("#6F9AA6")); setTextColor(Color.WHITE); textSize = 15f
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                maxLines = 3; setPadding(dp(16), dp(8), dp(16), dp(8))
                background = GradientDrawable().apply { setColor(Color.parseColor("#06151E")); cornerRadius = dp(22).toFloat(); setStroke(dp(1), Color.parseColor("#2A6577")) }
            }
            val send = TextView(this).apply {
                this.text = "➤"; setTextColor(Color.parseColor("#031018")); textSize = 20f; gravity = Gravity.CENTER; setPadding(dp(16), dp(8), dp(16), dp(8))
                background = GradientDrawable().apply { setColor(Color.parseColor("#7FE3F2")); cornerRadius = dp(22).toFloat() }
            }
            row.addView(edit, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(send, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
            box.addView(row)
            val dm = resources.displayMetrics
            val p = WindowManager.LayoutParams(
                minOf((dm.widthPixels * 0.94f).toInt(), dp(560)), WindowManager.LayoutParams.WRAP_CONTENT,
                if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT)
            p.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; p.y = dp(56)
            p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            // not focusable until she is tapped, so she never steals the keyboard from the app underneath
            edit.setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN && (p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) {
                    p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv(); try { wm.updateViewLayout(box, p) } catch (e: Exception) { }
                    edit.post { edit.requestFocus(); (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(edit, 0) }
                }
                false
            }
            send.setOnClickListener {
                val said = edit.text.toString().trim(); if (said.isEmpty()) return@setOnClickListener
                (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
                hideCard()                                  // sent: the card goes away at once, her answer comes later as a new one
                val app = applicationContext
                Thread {
                    try {
                        val act = MainActivity.instance
                        if (act != null && act.pageAlive()) act.runJs("window.dummyNotifReply&&dummyNotifReply(" + org.json.JSONObject.quote(said) + ")")
                        else NotifChat.answer(app, said)
                    } catch (e: Exception) { }
                }.start()
            }
            cardP = p; card = box
            try { wm.addView(box, p) } catch (e: Exception) { card = null }
        }
    }


    // her orb, the same one as in the app. mode: listening | thinking | talking | rest
    // her orb is for other apps only: never while her own screens are in front
    private fun inHerApp(): Boolean = try { val i = android.app.ActivityManager.RunningAppProcessInfo(); android.app.ActivityManager.getMyMemoryState(i); i.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND } catch (e: Exception) { false }

    fun orb(mode: String, force: Boolean = false) {
        main.post {
            if (force) away = false
            if (away) return@post
            if (inHerApp()) { hide(); return@post }
            if (!canDraw(this)) return@post
            ensure()
            if (!attached) attach()
            // she stays until you send her away (or flick her off the side): no timer takes her off the screen
            main.removeCallbacks(hideTask)
            setMode(if (mode == "rest") "listening" else mode)
        }
    }

    // show her newest text under the orb. An older one is replaced, never stacked.
    fun show(text: String, moodHex: String) {
        main.post {
            if (!canDraw(this) || inHerApp()) return@post
            ensure()
            val mood = try { Color.parseColor(moodHex) } catch (e: Exception) { 0xFF7FD8FF.toInt() }
            label!!.text = text
            label!!.visibility = View.VISIBLE
            (label!!.background as GradientDrawable).setStroke(dp(2), mood)
            if (!attached) attach()
            main.removeCallbacks(labelTask); main.postDelayed(labelTask, 20_000)
        }
    }

    // sent away: gone at once, and she stays gone
    fun leave() { away = true; main.post { main.removeCallbacks(labelTask); hide() } }

    fun hide() {
        main.post {
            main.removeCallbacks(hideTask)
            if (attached) { try { wm.removeView(box) } catch (e: Exception) {} }
            attached = false
            label?.visibility = View.GONE
            curMode = "idle"
        }
    }

    // drag her anywhere; flick her off the side to send her away; a plain tap opens the app
    private fun dragger(): View.OnTouchListener {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        return View.OnTouchListener { _, e ->
            val p = lp ?: return@OnTouchListener true
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = p.x; oy = p.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8)) moved = true
                    if (moved) { p.x = ox + dx.toInt(); p.y = (oy + dy.toInt()).coerceAtLeast(0); try { wm.updateViewLayout(box, p) } catch (x: Exception) { } }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) { val sp = MainActivity.instance?.speakingNow() ?: false; if (sp) MainActivity.instance?.interrupt() else openApp() }
                    else if (Math.abs(p.x) > resources.displayMetrics.widthPixels * 0.35) hide()

                }
            }
            true
        }
    }

    // she was heard wrongly or it was a false alarm: the floating orb goes away if it is only listening
    fun cancelListening() {
        // she is awake until sent away: a noise that was not for her changes nothing

    }

    private fun arm(ms: Long) { main.removeCallbacks(hideTask); main.postDelayed(hideTask, ms) }

    // how loud she is right now (0..1): the floating orb moves with her real voice
    fun level(v: Float) { if (pageReady && attached) main.post { web?.evaluateJavascript("window.setLevel&&setLevel($v)", null) } }

    private fun setMode(m: String) {
        curMode = m
        if (pageReady) web?.evaluateJavascript("window.setOrb&&setOrb('$m')", null)
    }

    private fun attach() {
        val root = box ?: return
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE
        val p = lp ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(50) }
        p.x = 0
        // ask the screen for its fastest refresh rate so the orb moves as smoothly as the phone can show
        try {
            @Suppress("DEPRECATION")
            val best = wm.defaultDisplay.supportedModes.maxOfOrNull { it.refreshRate } ?: 60f
            p.preferredRefreshRate = best
        } catch (e: Exception) { }
        lp = p
        try { wm.addView(root, p); attached = true } catch (e: Exception) { }
    }

    private fun openApp() {
        val said = label?.text?.toString() ?: ""
        hide()
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("reply", said).putExtra("tok", Sec.tok(this))
        )
    }

    // builds the floating view once: the orb on top, her text in a full-width bar below
    @android.annotation.SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun ensure() {
        if (box != null) return
        val dm = resources.displayMetrics
        val barW = dm.widthPixels - dp(16)
        val w = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            val loader = PageUpdate.loader(this@OverlayService)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = loader.shouldInterceptRequest(request.url)
                override fun onPageFinished(view: WebView?, url: String?) { pageReady = true; setMode(curMode) }
            }
            setOnTouchListener(dragger())
            loadUrl("https://appassets.androidplatform.net/assets/orb.html")
        }
        val bg = GradientDrawable().apply { setColor(0xEE0A1E29.toInt()); cornerRadius = dp(18).toFloat() }
        val t = TextView(this).apply {
            setTextColor(0xFFDDF4FF.toInt())
            textSize = 15f
            maxLines = 6
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = bg
            visibility = View.GONE
            setOnTouchListener(dragger())
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(w, LinearLayout.LayoutParams(dp(190), dp(210)))
            addView(t, LinearLayout.LayoutParams(barW, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        box = col; web = w; label = t
    }

    override fun onDestroy() {
        main.removeCallbacks(scrollTask)
        try { wake?.release() } catch (e: Exception) { }
        try { unregisterReceiver(batteryWatch) } catch (e: Exception) { }
        hide()
        try { web?.destroy() } catch (e: Exception) { }
        instance = null
        super.onDestroy()
    }
}
