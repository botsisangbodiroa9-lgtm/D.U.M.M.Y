package com.dummy.home

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import android.os.Looper
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

// Her ears. One small offline model (Vosk) hears everything, all on the phone.
//  - You say "hey dummy, what do you think about love?" in one breath.
//    She cuts off the wake word and sends the rest as your message.
//  - If you only say "dummy", she answers "Yes?" and takes your next sentence.
//  - After she answers, she keeps listening for a few seconds, so no wake word is needed.
//  - "take five" or "bye" sends her back to waiting.
//  - Sentences without the wake word (and outside that window) are ignored.
class Ear(
    private val act: Activity,
    private val speaker: Speaker,
    private val say: (String, String) -> Unit,
    private val heard: (String) -> Unit
) {
    companion object {
        const val MIC_CODE = 21
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private const val FOLLOW_UP_MS = 10_000L
        private const val MAX_PCM = 16000 * 2 * 25
        private const val QUIET_MS = 1500L        // normal pause before she answers
        private const val SHORT_MS = 2200L        // one or two words: maybe more is coming
        private const val HANGING_MS = 3500L      // sentence ends on "about", "the"...: she waits longer
        private val HANGING = setOf("about", "the", "a", "an", "and", "or", "but", "to", "of", "in", "on", "at", "for",
            "with", "from", "by", "which", "who", "whom", "whose", "my", "your", "his", "her", "their", "our", "some",
            "any", "if", "because", "so", "than", "as", "like", "is", "are", "was", "were", "into", "onto", "over",
            "under", "between", "through", "that", "this", "these", "those", "what", "when", "where", "why", "how",
            "i", "i'm", "you", "we", "they", "it", "its", "me", "can", "could", "would", "should", "will", "do", "does", "did")
        private val FILLER = setOf("hey", "hay", "hi", "hello", "okay", "ok", "so", "yo", "a")
        private val WAKE = Regex("^(dumm?(y|ie|ies|i|e)|dummy's|dumb(y|ie)?|dum|dami|dammy)$")
    }

    private val prefs = act.getSharedPreferences("dummy", android.content.Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    // off | wake | busy
    @Volatile var state = "off"
        private set

    val wakeOn: Boolean get() = prefs.getBoolean("earWake", true)

    private var model: Model? = null
    private var downloading = false
    private var vrec: Recognizer? = null
    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var accepting = false
    @Volatile private var followUntil = 0L
    // raw sound of what you say, so Whisper can hear it properly
    private val lock = Any()
    private val pre = java.util.ArrayDeque<ByteArray>()      // last 3 s, only used by the sound thread
    private val cap = ByteArrayOutputStream()
    @Volatile private var capturing = false
    private val http = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()
    private var lastPartial = ""
    private val pending = ArrayList<String>()   // finished pieces of what you are saying
    private var hearingSent = false
    private val commitTask = Runnable { commitNow() }
    private var afterPermission: (() -> Unit)? = null
    private val busyTimeout = Runnable { goWaiting(false) }

    fun hasMic() = act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun askMic(then: (() -> Unit)? = null) {
        afterPermission = then
        act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_CODE)
    }

    fun onPermission(granted: Boolean) {
        val next = afterPermission
        afterPermission = null
        if (granted) {
            OverlayService.instance?.refreshType()
            if (next != null) next() else resumeIfWanted()
        } else {
            prefs.edit().putBoolean("earWake", false).apply()
            state = "off"
            say("error", "She needs the microphone. Allow it in Android settings, then switch Always listening on.")
        }
    }

    // ---- switches -------------------------------------------------------------

    fun setWake(on: Boolean) {
        prefs.edit().putBoolean("earWake", on).apply()
        if (on) startWake() else { stopVosk(); main.removeCallbacks(busyTimeout); state = "off"; say("off", "") }
    }

    // called when the app opens: carry on listening
    fun resumeIfWanted() { if (wakeOn && state == "off" && hasMic()) startWake() }

    // ---- listening ------------------------------------------------------------

    private fun startWake() {
        if (!wakeOn) return
        if (!hasMic()) { askMic { startWake() }; return }
        if (state == "wake" || state == "busy") return
        ensureModel { beginVosk() }
    }

    private fun ensureModel(ready: () -> Unit) {
        val dir = File(act.filesDir, "vosk-model")
        if (model != null) { ready(); return }
        if (downloading) return
        downloading = true
        Thread {
            try {
                if (!File(dir, "ready").exists()) download(dir)
                val m = Model(dir.path)
                main.post { model = m; downloading = false; ready() }
            } catch (e: Exception) {
                main.post { downloading = false; say("error", "Could not load her ears (" + (e.message ?: "unknown") + "). Check your internet and try again.") }
            }
        }.start()
    }

    private class Counting(input: InputStream, val onBytes: (Long) -> Unit) : FilterInputStream(input) {
        private var n = 0L
        override fun read(): Int { val r = super.read(); if (r >= 0) { n++; onBytes(n) }; return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val r = super.read(b, off, len); if (r > 0) { n += r; onBytes(n) }; return r }
    }

    private fun download(dir: File) {
        val conn = URL(MODEL_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        val total = conn.contentLengthLong
        var last = -1
        val tmp = File(act.filesDir, "vosk-model-tmp")
        tmp.deleteRecursively(); tmp.mkdirs()
        val input = Counting(conn.inputStream) { got ->
            if (total > 0) {
                val pct = (got * 100 / total).toInt()
                if (pct != last) { last = pct; main.post { say("download", pct.toString()) } }
            }
        }
        ZipInputStream(input.buffered()).use { zin ->
            val buf = ByteArray(64 * 1024)
            var e = zin.nextEntry
            while (e != null) {
                val name = e.name.substringAfter('/', "")   // drop the top folder
                if (name.isNotEmpty()) {
                    val out = File(tmp, name)
                    if (!out.canonicalPath.startsWith(tmp.canonicalPath)) throw Exception("bad file in download")
                    if (e.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { o -> while (true) { val n = zin.read(buf); if (n <= 0) break; o.write(buf, 0, n) } }
                    }
                }
                e = zin.nextEntry
            }
        }
        dir.deleteRecursively()
        if (!tmp.renameTo(dir)) throw Exception("could not save the model")
        File(dir, "ready").writeText("ok")
    }

    private fun beginVosk() {
        val m = model ?: return
        if (!wakeOn || !hasMic() || worker != null) return
        try {
            val r = Recognizer(m, 16000.0f)
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            @Suppress("MissingPermission")
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16000))
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                rec.release(); r.close()
                say("error", "The microphone is being used by another app."); return
            }
            accepting = true; running = true; capturing = false
            synchronized(lock) { cap.reset() }
            pre.clear()
            vrec = r; state = "wake"; lastPartial = ""
            val t = Thread { loop(r, rec) }
            worker = t; t.start()
            say("wake", "")
        } catch (e: Exception) {
            say("error", "Could not start listening (" + (e.message ?: "unknown") + ").")
        }
    }

    // the sound thread: feeds the offline ears (to catch her name) and keeps the raw sound
    private fun loop(r: Recognizer, rec: AudioRecord) {
        val buf = ByteArray(4000)
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                val chunk = buf.copyOf(n)
                if (capturing) synchronized(lock) { if (cap.size() < MAX_PCM) cap.write(chunk) }
                else { pre.addLast(chunk); while (pre.size > 24) pre.removeFirst() }
                if (r.acceptWaveForm(chunk, n)) onFinalText(r.result) else partial(r.partialResult)
            }
        } catch (e: Exception) {
            main.post { say("error", "Microphone problem: " + (e.message ?: "unknown")) }
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            try { rec.release() } catch (e: Exception) { }
            try { r.close() } catch (e: Exception) { }
        }
    }

    private fun startCapture() {
        if (capturing) return
        synchronized(lock) { cap.reset(); for (c in pre) cap.write(c) }
        pre.clear()
        capturing = true
    }

    private fun grab(): ByteArray {
        capturing = false
        return synchronized(lock) { val b = cap.toByteArray(); cap.reset(); b }
    }

    private fun stopVosk() {
        accepting = false; running = false
        val t = worker; worker = null
        try { t?.join(600) } catch (e: Exception) { }
        vrec = null
        main.removeCallbacks(commitTask)
        pending.clear(); hearingSent = false
        capturing = false
    }

    // ---- what she hears -------------------------------------------------------

    private fun words(json: String?, key: String): List<String> {
        if (json == null) return emptyList()
        val t = try { JSONObject(json).optString(key, "") } catch (e: Exception) { "" }
        return t.lowercase().split(" ").filter { it.isNotEmpty() }
    }

    // live view of what she is hearing. While you are still talking, she never answers.
    private fun partial(json: String?) {
        if (!accepting) return
        val w = words(json, "partial")
        if (w.isEmpty()) return
        val t = w.joinToString(" ")
        if (t == lastPartial) return
        lastPartial = t
        if (!capturing && (withoutWake(w) != null || System.currentTimeMillis() < followUntil)) startCapture()
        main.post {
            if (state != "wake") return@post
            main.removeCallbacks(commitTask)          // you are still speaking: keep waiting
            val mine = pending.isNotEmpty() || withoutWake(w) != null || System.currentTimeMillis() < followUntil
            if (mine && !hearingSent) { hearingSent = true; say("hear", t) }   // orb wakes up at once
            say("partial", t)
        }
    }

    // finds the wake word and returns what is left; null if it was not said
    private fun withoutWake(w: List<String>): List<String>? {
        for (i in 0 until minOf(4, w.size)) {
            if (WAKE.matches(w[i]) && w.subList(0, i).all { it in FILLER }) {
                var cut = i + 1
                if (cut < w.size && w[i] in setOf("dumb", "dum") && w[cut] == "me") cut++
                return w.drop(cut)
            }
        }
        if (w.size >= 2 && WAKE.matches(w.last())) return w.dropLast(1)
        return null
    }

    private fun onFinalText(json: String?) {
        if (!accepting) return
        val w = words(json, "text")
        if (w.isEmpty()) return
        if (!capturing && (withoutWake(w) != null || System.currentTimeMillis() < followUntil)) startCapture()
        main.post { if (state == "wake") collect(w) }
    }

    // pieces of your sentence are collected here until you have really finished
    private fun collect(w: List<String>) {
        val mine = pending.isNotEmpty() || withoutWake(w) != null || System.currentTimeMillis() < followUntil
        if (!mine) { grab(); say("ignored", w.joinToString(" ")); return }
        pending.addAll(w)
        if (!hearingSent) { hearingSent = true; say("hear", pending.joinToString(" ")) }
        say("partial", pending.joinToString(" "))
        main.removeCallbacks(commitTask)
        main.postDelayed(commitTask, patience())
    }

    // how long to stay quiet before answering
    private fun patience(): Long {
        val all = pending.toList()
        val rest = withoutWake(all) ?: all
        if (rest.isEmpty()) return QUIET_MS                 // only her name
        val last = rest.last()
        val first = rest.first()
        return when {
            last in HANGING -> HANGING_MS
            rest.size >= 2 && first in setOf("tell", "show", "give", "ask", "help", "remind", "explain") && rest.size < 4 -> HANGING_MS
            rest.size < 3 -> SHORT_MS
            else -> QUIET_MS
        }
    }

    private fun commitNow() {
        if (state != "wake" || pending.isEmpty()) { pending.clear(); return }
        val vw = pending.toList()
        pending.clear(); hearingSent = false
        val pcm = grab()
        val key = prefs.getString("groqKey", "") ?: ""
        val inFollow = System.currentTimeMillis() < followUntil
        if (key.isBlank() || pcm.size < 12_000) { decide(vw, null, inFollow); return }
        // she has stopped hearing you; now Whisper writes down what you really said
        stopVosk(); state = "busy"
        say("process", "")
        main.removeCallbacks(busyTimeout); main.postDelayed(busyTimeout, 90_000)
        Thread {
            val text = try { whisper(key, pcm) } catch (e: Exception) { null }
            main.post { if (state == "busy") decide(vw, text, inFollow) }
        }.start()
    }

    private fun wav(pcm: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        fun i32(v: Int) { o.write(v and 255); o.write((v shr 8) and 255); o.write((v shr 16) and 255); o.write((v shr 24) and 255) }
        fun i16(v: Int) { o.write(v and 255); o.write((v shr 8) and 255) }
        o.write("RIFF".toByteArray()); i32(36 + pcm.size); o.write("WAVEfmt ".toByteArray())
        i32(16); i16(1); i16(1); i32(16000); i32(32000); i16(2); i16(16)
        o.write("data".toByteArray()); i32(pcm.size); o.write(pcm)
        return o.toByteArray()
    }

    // Groq Whisper: writes down exactly what you said. Returns null if it could not.
    private fun whisper(key: String, pcm: ByteArray): String? {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("language", "en")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("response_format", "json")
            .addFormDataPart("prompt", "Hey Dummy, a person speaking to their AI companion called Dummy. South African English.")
            .addFormDataPart("file", "speech.wav", wav(pcm).toRequestBody("audio/wav".toMediaType()))
            .build()
        val req = Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $key").post(body).build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            return JSONObject(res.body?.string() ?: return null).optString("text", "").trim().ifEmpty { null }
        }
    }

    private fun norm(t: String): List<String> =
        t.lowercase().replace(Regex("[^a-z0-9' ]"), " ").split(" ").filter { it.isNotEmpty() }

    // Whisper sometimes invents these from silence or noise
    private val PHANTOM = setOf("thank you", "thanks", "you", "bye", "thanks for watching", "thank you for watching", "okay", "the end")

    private fun decide(vw: List<String>, wtext: String?, inFollowUp: Boolean) {
        var wt = if (wtext != null) norm(wtext) else null
        if (wt != null && (wt.isEmpty() || wt.joinToString(" ") in PHANTOM)) wt = null
        val w = wt ?: vw
        val whole = w.joinToString(" ")
        var after = withoutWake(w)
        // Whisper may drop her name; the offline ears did hear it, so the whole text is the message
        if (after == null && wt != null && withoutWake(vw) != null) after = wt
        when {
            after != null && after.isEmpty() -> {
                say("heard", whole)
                stopVosk(); state = "busy"
                speaker.speak("Yes?", force = true)
                resumeWhenQuiet(true)
            }
            after != null || inFollowUp -> {
                val cmd = (after ?: w).joinToString(" ").trim()
                if (cmd.length < 2) { say("ignored", whole); if (state == "busy") goWaiting(inFollowUp); return }
                say("heard", cmd)
                stopVosk(); state = "busy"
                main.removeCallbacks(busyTimeout)
                main.postDelayed(busyTimeout, 90_000)
                heard(cmd)
            }
            else -> { say("ignored", whole); if (state == "busy") goWaiting(false) }
        }
    }

    // ---- after she has answered ------------------------------------------------

    // the page says the turn is over; when she has finished speaking, listen again
    fun turnDone(rest: Boolean) {
        if (state != "busy") return
        main.removeCallbacks(busyTimeout)
        resumeWhenQuiet(!rest)
    }

    private fun resumeWhenQuiet(followUp: Boolean) {
        main.removeCallbacks(busyTimeout)
        main.postDelayed(busyTimeout, 90_000)
        waitForSilence(0) { goWaiting(followUp) }
    }

    private fun waitForSilence(waited: Int, then: () -> Unit) {
        if (!speaker.busy || waited > 60_000) main.postDelayed(then, 500)
        else main.postDelayed({ waitForSilence(waited + 300, then) }, 300)
    }

    private fun goWaiting(followUp: Boolean) {
        main.removeCallbacks(busyTimeout)
        stopVosk()
        state = "off"
        followUntil = if (followUp) System.currentTimeMillis() + FOLLOW_UP_MS else 0L
        say("off", "")
        if (wakeOn) startWake()
    }

    // she must not hear herself
    fun onSpeakStart() { if (state == "wake") { stopVosk(); state = "off"; say("off", "") } }
    fun onSpeakEnd() { if (state == "off" && wakeOn && model != null) main.postDelayed({ startWake() }, 600) }

    fun shutdown() {
        main.removeCallbacksAndMessages(null)
        stopVosk()
        try { model?.close() } catch (e: Exception) { }
        model = null
    }
}
