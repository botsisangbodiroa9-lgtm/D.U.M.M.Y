package com.dummy.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import kotlin.math.sin

// Soft balls of deep colour floating along the bottom edge. They swell with his voice and with hers.
class GlowView(ctx: Context) : View(ctx) {
    companion object {
        @Volatile var mic = 0f        // how loud he is, 0..1
        @Volatile var voice = 0f      // how loud she is, 0..1
    }

    @Volatile var mode = "listening"  // listening | thinking | talking
    private val colours = intArrayOf(
        Color.parseColor("#6D4AFF"), Color.parseColor("#C2378B"), Color.parseColor("#1FA9C9"),
        Color.parseColor("#3D5AF1"), Color.parseColor("#E0607E"), Color.parseColor("#8B3FD1"))
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) }
    private var swell = 0f
    private var t = 0.0
    private var last = 0L

    override fun onDraw(c: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016 else ((now - last) / 1000.0).coerceAtMost(0.05); last = now
        t += dt * (if (mode == "thinking") 2.4 else 1.0)
        val heard = when (mode) { "talking" -> voice; "listening" -> mic; else -> 0f }
        swell += (heard - swell) * (if (heard > swell) 0.45f else 0.10f)
        voice *= 0.92f; mic *= 0.92f
        val w = width.toFloat(); val h = height.toFloat()
        val layer = c.saveLayer(0f, 0f, w, h, null)
        for (i in colours.indices) {
            val x = (w * (i + 0.5f) / colours.size + sin(t * (0.55 + i * 0.13) + i * 1.9).toFloat() * w * 0.11f)
            val bounce = sin(t * (1.1 + i * 0.21) + i).toFloat()
            val r = w * 0.17f + h * 0.10f * bounce + h * 0.55f * swell * (0.7f + 0.3f * sin(t * 7 + i * 2.3).toFloat())
            val y = h - h * 0.02f - h * 0.10f * (bounce + 1f) - h * 0.28f * swell
            val c0 = colours[i]
            paint.shader = RadialGradient(x, y, r.coerceAtLeast(1f), intArrayOf((c0 and 0x00FFFFFF) or (0xE6 shl 24), (c0 and 0x00FFFFFF) or (0x66 shl 24), c0 and 0x00FFFFFF), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r.coerceAtLeast(1f), paint)
        }
        c.restoreToCount(layer)
        if (isShown) postInvalidateOnAnimation()
    }

    override fun onVisibilityAggregated(visible: Boolean) { super.onVisibilityAggregated(visible); if (visible) { last = 0L; invalidate() } }
}
