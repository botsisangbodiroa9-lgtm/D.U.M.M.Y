package com.dummy.home

import android.content.Context
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sqrt

// how he sounded: speed, loudness, pitch and pauses measured on the phone, compared with how he usually sounds
object Tone {
    private const val RATE = 16000
    private const val FRAME = 640                      // 40 ms
    private val http = OkHttpClient.Builder().callTimeout(7, TimeUnit.SECONDS).build()

    fun measure(ctx: Context, pcm: ByteArray, words: Int): String {
        val s = ShortArray(pcm.size / 2) { ((pcm[2 * it + 1].toInt() shl 8) or (pcm[2 * it].toInt() and 255)).toShort() }
        val n = s.size / FRAME
        if (n < 10 || words < 2) return ""
        val level = DoubleArray(n) { f -> var e = 0.0; for (i in f * FRAME until (f + 1) * FRAME) e += s[i].toDouble() * s[i]; sqrt(e / FRAME) }
        val floor = level.sortedArray()[n / 10]
        val gate = maxOf(110.0, floor * 2.0)
        val voiced = (0 until n).filter { level[it] > gate }
        if (voiced.size < 8) return ""
        val secs = (voiced.last() - voiced.first() + 1) * FRAME / RATE.toDouble()
        var pauses = 0; var longest = 0
        for (i in 1 until voiced.size) { val gap = voiced[i] - voiced[i - 1] - 1; if (gap >= 15) { pauses++; longest = maxOf(longest, gap) } }
        val wpm = words / maxOf(secs, 1.0) * 60.0
        val loud = 20 * log10(voiced.sumOf { level[it] } / voiced.size)
        val pitches = voiced.filterIndexed { i, _ -> i % 2 == 0 }.mapNotNull { pitch(s, it * FRAME) }.sorted()
        val f0 = if (pitches.size >= 5) pitches[pitches.size / 2] else 0.0
        var spread = 0.0
        if (f0 > 0) spread = sqrt(pitches.map { val st = 12 * ln(it / f0) / ln(2.0); minOf(st * st, 100.0) }.average())

        val p = ctx.getSharedPreferences("tone", Context.MODE_PRIVATE)
        val count = p.getInt("n", 0)
        val uw = p.getFloat("wpm", 0f).toDouble(); val ul = p.getFloat("loud", 0f).toDouble(); val up = p.getFloat("f0", 0f).toDouble()
        val out = ArrayList<String>()
        out.add(if (count >= 5) { if (wpm > uw * 1.18) "talking faster than usual" else if (wpm < uw * 0.82) "talking slower than usual" else "his usual speed" }
                else { if (wpm > 175) "talking fast" else if (wpm < 105) "talking slowly" else "normal speed" })
        out[0] += " (about ${wpm.toInt()} words a minute)"
        if (count >= 5 && loud - ul > 4) out.add("louder than usual")
        if (count >= 5 && ul - loud > 4) out.add("quieter than usual")
        if (count >= 5 && f0 > 0 && up > 0 && f0 > up * 1.12) out.add("voice pitched higher than usual")
        if (count >= 5 && f0 > 0 && up > 0 && f0 < up * 0.9) out.add("voice pitched lower than usual")
        if (f0 > 0 && spread < 1.6) out.add("flat, even voice") else if (spread > 4.0) out.add("very lively, rising and falling voice")
        if (longest >= 38) out.add("long pauses") else if (pauses >= 4) out.add("many short pauses")

        if (words >= 4) {                                  // learn his normal voice slowly
            val k = 1.0 / minOf(count + 1, 30)
            fun mix(old: Double, now: Double) = (if (old == 0.0) now else old + (now - old) * k).toFloat()
            p.edit().putInt("n", count + 1).putFloat("wpm", mix(uw, wpm)).putFloat("loud", mix(ul, loud))
                .putFloat("f0", if (f0 > 0) mix(up, f0) else up.toFloat()).apply()
        }
        return out.joinToString(", ")
    }

    private fun pitch(s: ShortArray, from: Int): Double? {
        val lo = RATE / 400; val hi = RATE / 70
        if (from + FRAME + hi >= s.size) return null
        var e = 0.0; for (i in 0 until FRAME) e += s[from + i].toDouble() * s[from + i]
        if (e <= 0) return null
        val c = DoubleArray(hi + 1); var best = 0.0
        for (lag in lo..hi) {
            var x = 0.0; var y = 0.0
            for (i in 0 until FRAME) { val b = s[from + i + lag].toDouble(); x += s[from + i] * b; y += b * b }
            c[lag] = if (y > 0) x / sqrt(e * y) else 0.0
            if (c[lag] > best) best = c[lag]
        }
        if (best < 0.5) return null
        for (lag in lo + 1 until hi) if (c[lag] > best * 0.9 && c[lag] >= c[lag - 1] && c[lag] >= c[lag + 1]) return RATE.toDouble() / lag
        return null
    }

    // with a Gemini key, a model also listens to the recording itself and says how he sounds
    fun listen(key: String, wav: ByteArray): String {
        if (key.isEmpty() || wav.size > 4_000_000) return ""
        return try {
            val parts = JSONArray()
                .put(JSONObject().put("text", "Listen to how this person sounds, not only what they say. In one short sentence give their tone and likely mood, and say if you are unsure. No transcript."))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", Base64.encodeToString(wav, Base64.NO_WRAP))))
            val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts))).toString().toRequestBody("application/json".toMediaType())
            val req = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-lite-latest:generateContent").header("x-goog-api-key", key).post(body).build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return ""
                JSONObject(res.body?.string() ?: return "").getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts").getJSONObject(0).optString("text", "").trim().take(220)
            }
        } catch (e: Exception) { "" }
    }
}
