package com.dummy.home

import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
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
    private var orb: OrbView? = null
    private var label: TextView? = null
    private val hideTask = Runnable { hide() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "D.U.M.M.Y is awake", NotificationManager.IMPORTANCE_MIN))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val note = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this))
            .setContentTitle("D.U.M.M.Y is awake")
            .setSmallIcon(R.drawable.ic_launcher)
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
            startForeground(1, n, type)
        } else {
            startForeground(1, n)
        }
    }

    // called after the microphone is allowed, so she can listen while another app is open
    fun refreshType() { try { goForeground() } catch (e: Exception) { } }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // show her newest text. An older one is replaced, never stacked.
    fun show(text: String, moodHex: String) {
        main.post {
            if (!canDraw(this)) return@post
            val mood = try { Color.parseColor(moodHex) } catch (e: Exception) { 0xFF7FD8FF.toInt() }
            if (box == null) build()
            label!!.text = text
            (label!!.background as GradientDrawable).setStroke(dp(2), mood)
            orb!!.setMood(mood)
            main.removeCallbacks(hideTask)
            main.postDelayed(hideTask, HIDE_AFTER_MS)
        }
    }

    fun hide() {
        main.post {
            main.removeCallbacks(hideTask)
            box?.let { try { wm.removeView(it) } catch (e: Exception) {} }
            orb?.stop()
            box = null; orb = null; label = null
        }
    }

    private fun build() {
        val bg = GradientDrawable().apply {
            setColor(0xEE0A1E29.toInt())
            cornerRadius = dp(18).toFloat()
        }
        val t = TextView(this).apply {
            setTextColor(0xFFDDF4FF.toInt())
            textSize = 15f
            maxLines = 6
            maxWidth = dp(260)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = bg
        }
        val o = OrbView(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(o, LinearLayout.LayoutParams(dp(44), dp(44)))
            addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(6) })
            setOnClickListener {
                val said = label?.text?.toString() ?: ""
                hide()
                startActivity(
                    Intent(this@OverlayService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra("reply", said)
                )
            }
        }
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(90) }
        wm.addView(row, lp)
        box = row; orb = o; label = t
        o.start()
    }

    override fun onDestroy() {
        hide()
        instance = null
        super.onDestroy()
    }
}

// A small glowing orb that breathes while she is speaking.
class OrbView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var mood = 0xFF7FD8FF.toInt()
    private var pulse = 0f
    private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1400; repeatCount = ValueAnimator.INFINITE; repeatMode = ValueAnimator.REVERSE
        interpolator = LinearInterpolator()
        addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
    }

    fun setMood(c: Int) { mood = c; invalidate() }
    fun start() { if (!anim.isStarted) anim.start() }
    fun stop() { anim.cancel() }

    override fun onDraw(c: Canvas) {
        val r = width / 2f
        val rad = r * (0.7f + 0.3f * pulse)
        paint.shader = RadialGradient(r, r, rad, intArrayOf(Color.WHITE, mood, Color.TRANSPARENT), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(r, r, rad, paint)
    }
}
