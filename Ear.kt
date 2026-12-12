package com.dummy.home

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener as SysListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

// Her ears.
//  1. Waiting: a small offline model (Vosk) listens only for "dummy" / "hey dummy". Nothing leaves the phone.
//  2. After the wake word: Google's speech service turns what you say into text.
//  3. She answers by voice, then listens once more for a follow-up.
//  "take five" / "bye" sends her back to waiting.
class Ear(
    private val act: Activity,
    private val speaker: Speaker,
    private val say: (String, String) -> Unit,
    private val heard: (String) -> Unit
) {
    companion object {
        const val MIC_CODE = 21
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private val WAKE_WORD = Regex("^\\s*(?:(?:hey|hi|ok|okay)[ ,]+)?(?:dumm?(?:y|ie|i)|dumb(?:y|ie|me)|dami)\\b[ ,.!?]*", RegexOption.IGNORE_CASE)
    }

    private val prefs = act.getSharedPreferences("dummy", android.content.Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    // off | wake | paused | command | busy
    @Volatile var state = "off"
        private set

    val wakeOn: Boolean get() = prefs.getBoolean("earWake", false)

    private var model: Model? = null
    private var downloading = false
    private var vrec: Recognizer? = null
    private var svc: SpeechService? = null
    private var sys: SpeechRecognizer? = null
    private var afterPermission: (() -> Unit)? = null
    private val busyTimeout = Runnable { afterIdle() }

    private fun hasMic() = act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun askMic(then: () -> Unit) {
        afterPermission = then
        act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_CODE)
    }

    fun onPermission(granted: Boolean) {
        val next = afterPermission
        afterPermission = null
        if (granted) {
            OverlayService.instance?.refreshType()
            next?.invoke()
        } else {
            prefs.edit().putBoolean("earWake", false).apply()
            state = "off"
            say("error", "She needs the microphone. Allow it in Android settings, then try again.")
        }
    }

    // ---- switches -------------------------------------------------------------

    fun setWake(on: Boolean) {
        prefs.edit().putBoolean("earWake", on).apply()
        if (on) startWake() else { stopVosk(); stopCommand(); state = "off"; say("off", "") }
    }

    // called when the app opens: carry on listening if you asked her to
    fun resumeIfWanted() { if (wakeOn && state == "off" && hasMic()) startWake() }

    fun listenOnce() {
        if (!hasMic()) { askMic { listenOnce() }; return }
        stopVosk()
        startCommand(false)
    }

    // ---- waiting for the wake word -------------------------------------------

    private fun startWake() {
        if (!wakeOn) return
        if (!hasMic()) { askMic { startWake() }; return }
        if (state == "wake" || state == "command" || state == "busy") return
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
        if (!wakeOn || !hasMic()) return
        try {
            val r = Recognizer(m, 16000.0f, "[\"hey dummy\", \"hi dummy\", \"okay dummy\", \"dummy\", \"[unk]\"]")
            val s = SpeechService(r, 16000.0f)
            val ok = s.startListening(object : VoskListener {
                override fun onPartialResult(hypothesis: String?) {}
                override fun onResult(hypothesis: String?) { check(hypothesis) }
                override fun onFinalResult(hypothesis: String?) { check(hypothesis) }
                override fun onError(exception: Exception?) {
                    main.post { say("error", "Microphone problem: " + (exception?.message ?: "unknown")); stopVosk(); state = "off" }
                }
                override fun onTimeout() {}
            })
            if (!ok) { s.shutdown(); r.close(); say("error", "The microphone is being used by another app."); return }
            vrec = r; svc = s; state = "wake"; say("wake", "")
        } catch (e: Exception) {
            say("error", "Could not start listening (" + (e.message ?: "unknown") + ").")
        }
    }

    private fun check(json: String?) {
        if (json == null) return
        val text = try { JSONObject(json).optString("text", "") } catch (e: Exception) { "" }
        if (text.contains("dummy", ignoreCase = true)) main.post { if (state == "wake") onWake() }
    }

    private fun stopVosk() {
        try { svc?.stop() } catch (e: Exception) { }
        try { svc?.shutdown() } catch (e: Exception) { }
        try { vrec?.close() } catch (e: Exception) { }
        svc = null; vrec = null
        if (state == "wake") state = "paused"
    }

    private fun onWake() {
        stopVosk()
        try {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
            main.postDelayed({ tone.release() }, 500)
        } catch (e: Exception) { }
        main.postDelayed({ startCommand(false) }, 280)
    }

    // ---- listening to what you say --------------------------------------------

    private fun startCommand(followUp: Boolean) {
        stopCommand()
        if (!SpeechRecognizer.isRecognitionAvailable(act)) {
            say("error", "Install Speech Services by Google so she can hear you.")
            afterIdle(); return
        }
        state = "command"
        say("command", "")
        val r = SpeechRecognizer.createSpeechRecognizer(act)
        sys = r
        r.setRecognitionListener(object : SysListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: ""
                finishCommand(t, 0)
            }
            override fun onError(error: Int) { finishCommand("", error) }
        })
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-ZA")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, act.packageName)
        }
        r.startListening(i)
    }

    private fun stopCommand() {
        try { sys?.cancel() } catch (e: Exception) { }
        try { sys?.destroy() } catch (e: Exception) { }
        sys = null
    }

    private fun finishCommand(textIn: String, error: Int) {
        if (state != "command") return
        stopCommand()
        val text = textIn.replace(WAKE_WORD, "").trim()
        if (text.isEmpty()) {
            // nothing heard: 3 and 5 and 8 are network, client and busy problems; the rest is just silence
            if (error == 2 || error == 1 || error == 4) say("error", "Her ears need internet to turn your words into text.")
            afterIdle()
            return
        }
        state = "busy"
        say("heard", text)
        main.removeCallbacks(busyTimeout)
        main.postDelayed(busyTimeout, 90_000)
        heard(text)
    }

    // ---- after she has answered ------------------------------------------------

    // the page says the turn is over; once she has finished speaking, listen once more
    fun turnDone(rest: Boolean) {
        if (state != "busy") return
        main.removeCallbacks(busyTimeout)
        waitForSilence(0) {
            if (rest || !wakeOn) afterIdle() else startCommand(true)
        }
    }

    private fun waitForSilence(waited: Int, then: () -> Unit) {
        if (!speaker.busy || waited > 60_000) main.postDelayed(then, 500)
        else main.postDelayed({ waitForSilence(waited + 300, then) }, 300)
    }

    // go back to waiting for the wake word (or to off)
    private fun afterIdle() {
        main.removeCallbacks(busyTimeout)
        stopCommand()
        state = "off"
        say("off", "")
        if (wakeOn) startWake()
    }

    // she must not hear herself
    fun onSpeakStart() { if (state == "wake") { stopVosk(); say("off", "") } }
    fun onSpeakEnd() { if (state == "paused" && wakeOn) { state = "off"; main.postDelayed({ startWake() }, 600) } }

    fun shutdown() {
        main.removeCallbacksAndMessages(null)
        stopVosk(); stopCommand()
        try { model?.close() } catch (e: Exception) { }
        model = null
    }
}
