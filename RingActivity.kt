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
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

// "D.U.M.M.Y is calling": a ring screen. Answer opens her, awake and listening.
class RingActivity : Activity() {
    private var tone: Ringtone? = null
    private var vib: Vibrator? = null
    private val main = Handler(Looper.getMainLooper())
    private var reason = ""
    private var done = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        reason = intent?.getStringExtra("reason") ?: "I wanted to talk to you."
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun pill(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(40).toFloat() }

        val gold = Color.parseColor("#F2C768"); val pale = Color.parseColor("#FFE9B0")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.parseColor("#2A1F0A"), Color.parseColor("#120D04"), Color.parseColor("#050402")))
            setPadding(dp(28), dp(70), dp(28), dp(70))
        }
        root.addView(TextView(this).apply { text = "D.U.M.M.Y"; setTextColor(pale); textSize = 30f; gravity = Gravity.CENTER; letterSpacing = 0.22f; typeface = android.graphics.Typeface.SERIF })
        val calling = TextView(this).apply { text = "calling you"; setTextColor(Color.parseColor("#B1A07A")); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(10)); letterSpacing = 0.12f }
        root.addView(calling)

        // her picture with ripple rings, like a real call
        val stage = android.widget.FrameLayout(this)
        val size = dp(300)
        val rings = (0 until 3).map {
            android.view.View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.TRANSPARENT); setStroke(dp(2), gold) }
                alpha = 0f
            }.also { v -> stage.addView(v, android.widget.FrameLayout.LayoutParams(size, size, Gravity.CENTER)) }
        }
        val pic = Powers.avatar(this)
        val face: android.view.View = if (pic != null) android.widget.ImageView(this).apply {
            setImageBitmap(pic); scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        } else TextView(this).apply {
            text = "D"; setTextColor(pale); textSize = 64f; gravity = Gravity.CENTER; typeface = android.graphics.Typeface.SERIF
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; colors = intArrayOf(Color.parseColor("#5A4416"), Color.parseColor("#1A1206")) }
        }
        val fs = dp(170)
        face.outlineProvider = object : android.view.ViewOutlineProvider() { override fun getOutline(v: android.view.View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height) } }
        face.clipToOutline = true
        stage.addView(face, android.widget.FrameLayout.LayoutParams(fs, fs, Gravity.CENTER))
        root.addView(stage, LinearLayout.LayoutParams(size, size))
        rings.forEachIndexed { i, v ->
            val sx = android.animation.PropertyValuesHolder.ofFloat("scaleX", 0.58f, 1f)
            val sy = android.animation.PropertyValuesHolder.ofFloat("scaleY", 0.58f, 1f)
            val al = android.animation.PropertyValuesHolder.ofFloat("alpha", 0.75f, 0f)
            android.animation.ObjectAnimator.ofPropertyValuesHolder(v, sx, sy, al).apply {
                duration = 2400; startDelay = i * 800L; repeatCount = android.animation.ValueAnimator.INFINITE
                interpolator = android.view.animation.DecelerateInterpolator(); start()
            }
        }
        // the dots after "calling you" move, so the screen feels alive
        var dots = 0
        val tick = object : Runnable { override fun run() { dots = (dots + 1) % 4; calling.text = "calling you" + ".".repeat(dots); main.postDelayed(this, 500) } }
        main.postDelayed(tick, 500)

        root.addView(android.view.View(this), LinearLayout.LayoutParams(1, 0, 1f))
        fun round(color: Int, glyph: String, label: String, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(TextView(this@RingActivity).apply {
                text = glyph; setTextColor(Color.WHITE); textSize = 30f; gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
                elevation = dp(8).toFloat(); setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(dp(76), dp(76)))
            addView(TextView(this@RingActivity).apply { text = label; setTextColor(Color.parseColor("#B1A07A")); textSize = 13f; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) })
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val no = round(Color.parseColor("#C0392B"), "\u2715", "Decline") { finishRing(false) }
        val yes = round(Color.parseColor("#1E9E5A"), "\u260E", "Answer") { finishRing(true) }
        row.addView(no, LinearLayout.LayoutParams(dp(120), LinearLayout.LayoutParams.WRAP_CONTENT))
        row.addView(android.view.View(this), LinearLayout.LayoutParams(dp(60), 1))
        row.addView(yes, LinearLayout.LayoutParams(dp(120), LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(row)
        android.animation.ObjectAnimator.ofFloat(yes, "translationY", 0f, -dp(10).toFloat(), 0f).apply { duration = 900; repeatCount = android.animation.ValueAnimator.INFINITE; start() }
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
        main.postDelayed({ if (!done) { Powers.notify(applicationContext, 7778, "Missed call from D.U.M.M.Y", "Tap to call her back"); finishRing(false, quiet = true) } }, 45_000)
    }

    private fun finishRing(answered: Boolean, quiet: Boolean = false) {
        if (done) return
        done = true
        main.removeCallbacksAndMessages(null)
        try { tone?.stop() } catch (e: Exception) { }
        try { vib?.cancel() } catch (e: Exception) { }
        (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(7777)
        if (answered) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("answered", reason))
        } else if (!quiet) {
            MainActivity.instance?.runJs("window.dummyDeclined&&dummyDeclined()")
        }
        finish()
    }

    override fun onDestroy() {
        try { tone?.stop() } catch (e: Exception) { }
        try { vib?.cancel() } catch (e: Exception) { }
        super.onDestroy()
    }
}
