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

// "Buddy is calling": a full-screen call like a real phone call: round green button answers, round red declines.
// Answered, declined or missed: she is told every time, remembers it, and learns from it.
class RingActivity : Activity() {
    private var tone: Ringtone? = null
    private var vib: Vibrator? = null
    private val main = Handler(Looper.getMainLooper())
    private var reason = ""
    private var done = false
    private var ended = false
    private var callStart = 0L
    private var attempt = 1
    private var capView: TextView? = null
    private var youView: TextView? = null
    private var statView: TextView? = null
    companion object { @Volatile var live: RingActivity? = null; @Volatile var ringing = false }

    // her words and what she is doing, shown on the call like a real caller
    fun caption(t: String) { runOnUiThread { capView?.text = t.replace(Regex("[({\\[][^)}\\]]*[)}\\]]"), "").replace(Regex("\\s+"), " ").trim().take(220) } }
    fun heard(t: String) { runOnUiThread { youView?.text = if (t.isBlank()) "" else "You: " + t.trim().take(160) } }
    fun status(s: String) { runOnUiThread { statView?.text = s } }

    // her full picture edge to edge, with soft dark glass at the top and bottom so words and buttons read easily
    private fun backdrop(root: FrameLayout) {
        val pale = Color.parseColor("#B0EFFF")
        val pic = Powers.avatar(this, 2600)
        if (pic != null) root.addView(ImageView(this).apply { setImageBitmap(pic); scaleType = ImageView.ScaleType.CENTER_CROP; setLayerType(View.LAYER_TYPE_HARDWARE, null) }, FrameLayout.LayoutParams(-1, -1))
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
        statView = head.getChildAt(2) as TextView
        capView = TextView(this).apply { setTextColor(Color.WHITE); textSize = 17f; gravity = Gravity.CENTER; setShadowLayer(10f, 0f, 2f, Color.BLACK); setPadding(dp(28), dp(10), dp(28), dp(10)); maxLines = 4 }
        val panel = FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(Color.parseColor("#99051218")); setStroke(dp(1), Color.parseColor("#4468D6F2")) } }
        youView = TextView(this).apply { setTextColor(Color.parseColor("#B0EFFF")); textSize = 14f; gravity = Gravity.CENTER; setPadding(dp(24), dp(10), dp(24), 0); maxLines = 2; typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.ITALIC) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(youView, LinearLayout.LayoutParams(-1, -2)); col.addView(capView, LinearLayout.LayoutParams(-1, -2))
        panel.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        // she keeps her ears open for the whole call: every few seconds, if she fell back to resting, she wakes again
        main.postDelayed(object : Runnable { override fun run() { if (live === this@RingActivity && !ended) { MainActivity.instance?.keepListening(); main.postDelayed(this, 3000) } } }, 3000)
        root.addView(panel, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = dp(18); rightMargin = dp(18); bottomMargin = dp(190) })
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
        attempt = intent?.getIntExtra("attempt", 1) ?: 1
        ringing = true
        MainActivity.instance?.runJs("window.dummyRinging&&dummyRinging(" + org.json.JSONObject.quote(reason) + ")")     // she thinks of her first words while it rings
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
        val calling = TextView(this).apply { text = if (attempt > 1) "calling you again" else "calling you"; setTextColor(pale); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, 0); letterSpacing = 0.1f; setShadowLayer(8f, 0f, 1f, Color.BLACK) }
        head.addView(calling)
        root.addView(head, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { topMargin = dp(70) })
        var dots = 0
        main.postDelayed(object : Runnable { override fun run() { dots = (dots + 1) % 4; calling.text = (if (attempt > 1) "calling you again" else "calling you") + ".".repeat(dots); main.postDelayed(this, 500) } }, 500)

        // two round buttons like a real phone: red declines, green answers
        fun roundBtn(color: String, rot: Float, label: String, side: Int, action: () -> Unit) {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val b = TextView(this).apply {
                text = if (rot == 0f) "\uD83D\uDCDE" else "\u2715"; rotation = 0f; textSize = if (rot == 0f) 34f else 30f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                background = circle(Color.parseColor(color)); elevation = dp(6).toFloat(); setOnClickListener { action() }
            }
            col.addView(b, LinearLayout.LayoutParams(dp(78), dp(78)))
            col.addView(TextView(this).apply { text = label; setTextColor(pale); textSize = 13f; gravity = Gravity.CENTER; letterSpacing = 0.08f; setPadding(0, dp(8), 0, 0) })
            root.addView(col, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or side).apply { bottomMargin = dp(80); if (side == Gravity.START) leftMargin = dp(56) else rightMargin = dp(56) })
            android.animation.ObjectAnimator.ofFloat(b, "scaleX", 1f, if (side == Gravity.END) 1.1f else 1f, 1f).apply { duration = 1100; repeatCount = android.animation.ValueAnimator.INFINITE; start() }
            if (side == Gravity.END) android.animation.ObjectAnimator.ofFloat(b, "scaleY", 1f, 1.1f, 1f).apply { duration = 1100; repeatCount = android.animation.ValueAnimator.INFINITE; start() }
        }
        roundBtn("#E5483B", 135f, "Decline", Gravity.START) { finishRing("declined") }
        roundBtn("#34C759", 0f, "Answer", Gravity.END) { finishRing("answered") }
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
            callStart = android.os.SystemClock.elapsedRealtime(); live = this; m.answeredCall(reason); callScreen(); return      // she is on the line: stay on the call screen
        }
        if (result == "answered") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("answered", reason).putExtra("tok", Sec.tok(this)))
        } else {
            logCall(result)
            Powers.redial(applicationContext, reason, attempt)
            MainActivity.instance?.runJs("window.dummyCallSync&&dummyCallSync()")
        }
        finish()
    }

    override fun onDestroy() {
        ringing = false
        if (live === this) live = null
        try { tone?.stop() } catch (e: Exception) { }
        try { vib?.cancel() } catch (e: Exception) { }
        super.onDestroy()
    }
}
