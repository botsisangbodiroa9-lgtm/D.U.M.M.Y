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

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#050B12")); setPadding(dp(28), dp(60), dp(28), dp(60))
        }
        root.addView(TextView(this).apply { text = "D.U.M.M.Y"; setTextColor(Color.parseColor("#7FD8FF")); textSize = 34f; gravity = Gravity.CENTER; letterSpacing = 0.2f })
        root.addView(TextView(this).apply { text = "is calling you"; setTextColor(Color.parseColor("#8FB8C8")); textSize = 16f; gravity = Gravity.CENTER; setPadding(0, dp(6), 0, dp(30)) })
        root.addView(TextView(this).apply { text = reason; setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER; setPadding(dp(10), 0, dp(10), dp(60)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val no = Button(this).apply { text = "Decline"; setTextColor(Color.WHITE); background = pill(Color.parseColor("#C0392B")); setOnClickListener { finishRing(false) } }
        val yes = Button(this).apply { text = "Answer"; setTextColor(Color.WHITE); background = pill(Color.parseColor("#1E9E5A")); setOnClickListener { finishRing(true) } }
        row.addView(no, LinearLayout.LayoutParams(dp(130), dp(60)).apply { rightMargin = dp(20) })
        row.addView(yes, LinearLayout.LayoutParams(dp(130), dp(60)))
        root.addView(row)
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
        main.postDelayed({ if (!done) { Powers.notify(applicationContext, 7778, "Missed call from D.U.M.M.Y", reason); finishRing(false, quiet = true) } }, 45_000)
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
