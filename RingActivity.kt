package com.dummy.home

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

// "Buddy is calling": a full-screen call like a real phone call. Swipe right to answer, left to decline.
// Answered, declined or missed: she is told every time, remembers it, and learns from it.
class RingActivity : Activity() {
    private var tone: Ringtone? = null
    private var vib: Vibrator? = null
    private val main = Handler(Looper.getMainLooper())
    private var reason = ""
    private var done = false
    private var ended = false
    private var callStart = 0L
    companion object { @Volatile var live: RingActivity? = null }

    // her full picture edge to edge, with soft dark glass at the top and bottom so words and buttons read easily
    private fun backdrop(root: FrameLayout) {
        val pale = Color.parseColor("#B0EFFF")
        val pic = Powers.avatar(this)
        if (pic != null) root.addView(ImageView(this).apply { setImageBitmap(pic); scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(-1, -1))
        else root.addView(TextView(this).apply {
            text = "B"; setTextColor(pale); textSize = 140f; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.SERIF
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.parseColor("#0E3A46"), Color.parseColor("#020608")))
        }, FrameLayout.LayoutParams(-1, -1))
        root.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.parseColor("#CC020608"), Color.TRANSPARENT)) }, FrameLayout.LayoutParams(-1, (resources.displayMetrics.density * 260).toInt(), Gravity.TOP))
        root.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Color.parseColor("#EE020608"), Color.TRANSPARENT)) }, FrameLayout.LayoutParams(-1, (resources.displayMetrics.density * 300).toInt(), Gravity.BOTTOM))
    }

    // the call after he answers: she stays on the line, the timer runs, he hangs up when he wants; the app itself stays out of sight
    private fun callScreen() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val pale = Color.parseColor("#B0EFFF")
        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#020608")) }
        backdrop(root)
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        head.addView(TextView(this).apply { text = "Buddy"; setTextColor(Color.WHITE); textSize = 34f; gravity = Gravity.CENTER; letterSpacing = 0.16f; setShadowLayer(12f, 0f, 2f, Color.BLACK) })
        head.addView(android.widget.Chronometer(this).apply { setTextColor(pale); textSize = 20f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0); base = android.os.SystemClock.elapsedRealtime(); start() })
        head.addView(TextView(this).apply { text = "on the line"; setTextColor(Color.parseColor("#80B0EFFF")); textSize = 13f; gravity = Gravity.CENTER; letterSpacing = 0.1f })
        root.addView(head, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(70) })
        val end = TextView(this).apply {
            text = "\u260E"; rotation = 135f; textSize = 30f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E5483B")) }; elevation = dp(6).toFloat()
        }
        end.setOnClickListener { hangUp() }
        root.addView(end, FrameLayout.LayoutParams(dp(76), dp(76), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(90) })
        root.addView(TextView(this).apply { text = "End call"; setTextColor(pale); textSize = 12f; gravity = Gravity.CENTER; letterSpacing = 0.1f }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(60) })
        setContentView(root)
    }

    fun hangUp() {
        if (ended) return
        ended = true
        val secs = (android.os.SystemClock.elapsedRealtime() - callStart) / 1000
        MainActivity.instance?.runJs("window.dummyCallEnded&&dummyCallEnded($secs)")
        finish()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() { if (live !== this) super.onBackPressed() }       // during a call the back button does nothing, like a real call

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        reason = intent?.getStringExtra("reason") ?: "I wanted to talk to you."
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun circle(color: Int) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        val pale = Color.parseColor("#B0EFFF"); val glow = Color.parseColor("#68D6F2")

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#020608")) }
        backdrop(root)

        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        head.addView(TextView(this).apply { text = "Buddy"; setTextColor(Color.WHITE); textSize = 34f; gravity = Gravity.CENTER; letterSpacing = 0.16f; setShadowLayer(12f, 0f, 2f, Color.BLACK) })
        val calling = TextView(this).apply { text = "calling you"; setTextColor(pale); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0); letterSpacing = 0.1f; setShadowLayer(8f, 0f, 1f, Color.BLACK) }
        head.addView(calling)
        root.addView(head, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(70) })
        var dots = 0
        main.postDelayed(object : Runnable { override fun run() { dots = (dots + 1) % 4; calling.text = "calling you" + ".".repeat(dots); main.postDelayed(this, 500) } }, 500)

        // the swipe slider: left = decline, right = answer
        val tw = resources.displayMetrics.widthPixels - dp(56); val th = dp(80); val hs = dp(68)
        val track = FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(40).toFloat(); setColor(Color.parseColor("#33FFFFFF")); setStroke(dp(1), Color.parseColor("#66B0EFFF")) } }
        track.addView(TextView(this).apply { text = "\u2715"; setTextColor(Color.parseColor("#FF6B5E")); textSize = 24f; gravity = Gravity.CENTER }, FrameLayout.LayoutParams(dp(70), -1, Gravity.START))
        track.addView(TextView(this).apply { text = "\u260E"; setTextColor(Color.parseColor("#4CE58A")); textSize = 24f; gravity = Gravity.CENTER }, FrameLayout.LayoutParams(dp(70), -1, Gravity.END))
        track.addView(TextView(this).apply { text = "slide to answer"; setTextColor(Color.parseColor("#C8F4FF")); textSize = 13f; gravity = Gravity.CENTER; letterSpacing = 0.14f }, FrameLayout.LayoutParams(-1, -1))
        val handle = TextView(this).apply { text = "\u2039  \u203A"; setTextColor(Color.parseColor("#04161B")); textSize = 22f; gravity = Gravity.CENTER; background = circle(Color.WHITE); elevation = dp(8).toFloat() }
        track.addView(handle, FrameLayout.LayoutParams(hs, hs, Gravity.CENTER))
        val max = (tw - hs) / 2f - dp(6)
        var x0 = 0f
        handle.setOnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; v.parent.requestDisallowInterceptTouchEvent(true); true }
                MotionEvent.ACTION_MOVE -> {
                    val x = (e.rawX - x0).coerceIn(-max, max); v.translationX = x
                    (v.background as GradientDrawable).setColor(if (x > max * 0.5f) Color.parseColor("#4CE58A") else if (x < -max * 0.5f) Color.parseColor("#FF6B5E") else Color.WHITE)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val x = v.translationX
                    if (x > max * 0.8f) finishRing("answered") else if (x < -max * 0.8f) finishRing("declined")
                    else { v.animate().translationX(0f).setDuration(180).start(); (v.background as GradientDrawable).setColor(Color.WHITE) }
                    true
                }
                else -> false
            }
        }
        root.addView(track, FrameLayout.LayoutParams(tw, th, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(70) })
        android.animation.ObjectAnimator.ofFloat(handle, "translationX", 0f, dp(10).toFloat(), 0f).apply { duration = 1400; repeatCount = android.animation.ValueAnimator.INFINITE; start() }
        setContentView(root)

        try {
            tone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
            if (Build.VERSION.SDK_INT >= 28) tone?.isLooping = true
            tone?.play()
        } catch (e: Exception) { }
        try {
            vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= 26) vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 500), 0))
            else @Suppress("DEPRECATION") vib?.vibrate(longArrayOf(0, 700, 500), 0)
        } catch (e: Exception) { }
        main.postDelayed({ if (!done) { Powers.notify(applicationContext, 7778, "Missed call from Buddy", "Tap to call her back"); finishRing("missed") } }, 45_000)
    }

    // she is told what happened, even when her page is closed: it waits for her and is read when she opens
    private fun logCall(kind: String) {
        try {
            val p = getSharedPreferences("dummy", Context.MODE_PRIVATE)
            val a = try { org.json.JSONArray(p.getString("callEvents", "[]")) } catch (e: Exception) { org.json.JSONArray() }
            a.put(org.json.JSONObject().put("k", kind).put("why", reason).put("t", System.currentTimeMillis()))
            while (a.length() > 10) a.remove(0)
            p.edit().putString("callEvents", a.toString()).apply()
        } catch (e: Exception) { }
    }

    private fun finishRing(result: String) {
        if (done) return
        done = true
        main.removeCallbacksAndMessages(null)
        try { tone?.stop() } catch (e: Exception) { }
        try { vib?.cancel() } catch (e: Exception) { }
        (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(7777)
        val m = MainActivity.instance
        if (result == "answered" && m != null) {
            m.answeredCall(reason); callStart = android.os.SystemClock.elapsedRealtime(); live = this; callScreen(); return      // she is on the line: stay on the call screen
        }
        if (result == "answered") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("answered", reason))
        } else {
            logCall(result)
            MainActivity.instance?.runJs("window.dummyCallSync&&dummyCallSync()")
        }
        finish()
    }

    override fun onDestroy() {
        if (live === this) live = null
        try { tone?.stop() } catch (e: Exception) { }
        try { vib?.cancel() } catch (e: Exception) { }
        super.onDestroy()
    }
}
