package com.dummy.home

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.math.sqrt

// Her ears.
//  RESTING: the microphone is open, but only her name matters. A tiny offline model
//           (Vosk) spots "dummy" / "hey dummy". Nothing else is kept or sent anywhere.
//  AWAKE:   she hears everything you say, sentence by sentence. Groq Whisper writes each
//           sentence down (accents, names, numbers: it gets them right). She stays awake
//           until you say "take five", "sleep", "bye"..., or about 5 minutes of silence.
//  She waits for you to finish (about 1.3 s of quiet), and waits longer when a sentence
//  stops on a hanging word like "tell me about".
//  The microphone stays open while she talks, but she throws that sound away.
class Ear(
    private val act: Activity,
    private val speaker: Speaker,
    private val say: (String, String) -> Unit,
    private val heard: (String) -> Unit
) {
    companion object {
        const val MIC_CODE = 21
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        private const val CHUNK = 4000                       // 125 ms of sound
        private const val END_CHUNKS = 8                     // 1 s of quiet ends what you said; if you carry on, the carry logic below joins the pieces
        private const val REC_MAX = 16000 * 2 * 180     // three minutes
        private const val MAX_PCM = 16000 * 2 * 90           // longest turn: 90 s
        private const val MIN_PCM = 16000 * 2 * 35 / 100      // shortest sentence worth sending: 0.6 s
        private const val CARRY_MS = 1_500L                  // wait this long after a hanging sentence
        private const val IDLE_SLEEP_MS = 0L                 // she never leaves on her own: only you send her away
        private val HANGING = setOf("about", "the", "a", "an", "and", "or", "but", "to", "of", "in", "on", "at", "for",
            "with", "from", "by", "which", "who", "whose", "my", "your", "his", "her", "their", "our", "some", "any",
            "if", "because", "so", "than", "as", "like", "into", "over", "between", "through", "that", "these", "those")
        private val STARTERS = setOf("tell", "show", "give", "ask", "help", "remind", "explain")
        private val WAKE = Regex("^(budd(y|ie|ies|i|ey|ys)|buddy's|buddi|bhuddy|baddy|dumm?(y|ie|ies|i|ey|e|a)|dummy's|dumby|dumbie|dumi|dhumi|tummy|tommy|tumi|thummy|dami|domi|dummies|dumdum|dumme|dummi)$")
        private val FILLER = setOf("hey", "hay", "hi", "hello", "okay", "ok", "so", "yo", "a", "oh", "uh", "um")
        // Whisper sometimes invents these out of noise
        private val PHANTOM = setOf("thank you", "thanks", "you", "bye", "bye bye", "thanks for watching", "thank you for watching", "thank you so much", "the end", "uh", "um", "hmm", "mm", "mhm", "music", "applause", "laughter", "subscribe", "please subscribe", "like and subscribe", "see you next time", "see you in the next video", "subtitles by the amara org community")
    }

    private val prefs = act.getSharedPreferences("dummy", android.content.Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    // off | rest | awake      (what the page is told: download, wake=resting, awake, hear, process, heard, ignored, off, error)
    @Volatile var mode = "off"
        private set

    val wakeOn: Boolean get() = prefs.getBoolean("earWake", true)

    private var model: Model? = null
    private var downloading = false
    private var worker: Thread? = null
    @Volatile private var running = false
    // ---- if the page (her brain) is slow or frozen in the background, the phone answers by itself ----
    @Volatile var sendTs = 0L
    @Volatile private var acked = false
    @Volatile private var jsSpoke = false
    @Volatile private var nativeTaken = false
    private var lastCmd = ""
    private val memo = ArrayList<Pair<String, String>>()
    private val ackCheck = Runnable { if (!acked && turnBusy) nativeAnswer(lastCmd) }
    private val answerCheck = Runnable { if (turnBusy && !jsSpoke && !speaker.busy) nativeAnswer(lastCmd) }
    fun ack(ts: Long): Boolean { if (ts != sendTs || nativeTaken) return false; acked = true; return true }
    fun onJsSpoke() { jsSpoke = true }
    private fun stamp() { sendTs = System.currentTimeMillis(); nativeTaken = false; acked = false; jsSpoke = false }

    @Volatile private var speechOn = false          // you are talking right now: she waits
    private var inflight = 0                        // sentences still being written down
    @Volatile private var paused = false           // she is talking: throw the sound away
    private var afterPermission: (() -> Unit)? = null
    private val whisperPool = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()

    // main-thread state
    private var carry: List<String> = emptyList()  // a sentence that stopped on a hanging word
    private var queued: String? = null             // what you said while she was still answering
    private var turnBusy = false
    private val flushTask = Runnable { flushCarry() }
    private val idleTask = Runnable { fallAsleep(true) }
    private val busyTimeout = Runnable { turnBusy = false; queued = null }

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
            mode = "off"
            say("error", "She needs the microphone. Allow it in Android settings, then switch Always listening on.")
        }
    }

    // ---- switches -------------------------------------------------------------

    fun setWake(on: Boolean) {
        prefs.edit().putBoolean("earWake", on).apply()
        if (on) startWake() else { stopListening(); mode = "off"; Music.listening(act.applicationContext, false); say("off", "") }
    }

    // called when the app opens: carry on listening
    fun resumeIfWanted() { if (wakeOn && mode == "off" && hasMic()) startWake() }

    private fun startWake() {
        if (!wakeOn) return
        if (!hasMic()) { askMic { startWake() }; return }
        if (mode != "off") return
        ensureModel { beginListening() }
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

    // ---- the microphone ---------------------------------------------------------

    private fun beginListening() {
        val m = model ?: return
        if ((!wakeOn && !callMode) || !hasMic() || worker != null) return
        try {
            // this recognizer only knows her name: very good at spotting it, nothing else
            val wakeRec = Recognizer(m, 16000.0f, "[\"buddy\", \"hey buddy\", \"hi buddy\", \"hello buddy\", \"yo buddy\", \"oi buddy\", \"wake up buddy\", \"buddy wake up\", \"come here buddy\", \"come on buddy\", \"good morning buddy\", \"morning buddy\", \"dummy\", \"hey dummy\", \"hay dummy\", \"wake up\", \"dummy wake up\", \"wake up dummy\", \"come back\", \"are you there\", \"you there\", \"hello dummy\", \"hi dummy\", \"yo dummy\", \"oi dummy\", \"come here\", \"come here dummy\", \"come on dummy\", \"wake\", \"are you awake\", \"are you up\", \"you awake\", \"where are you\", \"where did you go\", \"i am back\", \"i need you\", \"rise and shine\", \"get up\", \"talk to me\", \"listen to me\", \"speak to me\", \"say something\", \"good morning dummy\", \"morning dummy\", \"wake up now\", \"please wake up\", \"hey dummy wake up\", \"[unk]\"]")
            val minBuf = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            @Suppress("MissingPermission")
            val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 32000))
            // let the phone lift quiet voices too
            try { android.media.audiofx.AutomaticGainControl.create(rec.audioSessionId)?.setEnabled(true) } catch (x: Exception) { }
            // echo cancelling where the phone has it. No noise remover: it shaves off parts of words and Whisper then guesses
            try { if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) android.media.audiofx.AcousticEchoCanceler.create(rec.audioSessionId)?.setEnabled(true) } catch (x: Exception) { }
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                rec.release(); wakeRec.close()
                say("error", "The microphone is being used by another app."); return
            }
            running = true; paused = false
            mode = if (callMode) "awake" else "rest"
            val cmdRec = Recognizer(m, 16000.0f, "[\"rest\", \"sleep\", \"go to sleep\", \"go to rest\", \"go rest\", \"go away\", \"leave\", \"leave me alone\", \"stop\", \"stop listening\", \"quiet\", \"be quiet\", \"shut up\", \"goodbye\", \"bye\", \"good night\", \"goodnight\", \"enough\", \"hide\", \"disappear\", \"dismiss\", \"pause\", \"you can go\", \"that's all\", \"never mind\", \"see you later\", \"take five\", \"get some rest\", \"you should rest\", \"dummy\", \"please\", \"now\", \"wait\", \"hold on\", \"hush\", \"stop it\", \"stop talking\", \"silence\", \"go sleep\", \"go and rest\", \"rest up\", \"have a rest\", \"take a nap\", \"take a break\", \"nap\", \"get some sleep\", \"sleep tight\", \"night night\", \"sweet dreams\", \"see you tomorrow\", \"see you soon\", \"talk later\", \"catch you later\", \"later\", \"that will be all\", \"that is it\", \"that is enough\", \"off you go\", \"run along\", \"power off\", \"switch off\", \"turn off\", \"shut down\", \"sign off\", \"go quiet\", \"go silent\", \"be silent\", \"go offline\", \"you are done\", \"you can leave\", \"take ten\", \"call it a day\", \"thank you\", \"thanks\", \"take five thank you\", \"[unk]\"]")
            val liveRec = Recognizer(m, 16000.0f)            // free words: the live subtitles of what you say
            val t = Thread { loop(rec, wakeRec, cmdRec, liveRec) }
            worker = t; t.start()
            say(if (callMode) "awake" else "wake", "")
        } catch (e: Exception) {
            say("error", "Could not start listening (" + (e.message ?: "unknown") + ").")
        }
    }

    private fun stopListening() {
        running = false; recOn = false; recFlush = false
        val t = worker; worker = null
        try { t?.join(800) } catch (e: Exception) { }
        main.removeCallbacks(flushTask); main.removeCallbacks(idleTask)
        carry = emptyList()
    }

    // turns the volume up (with a safe ceiling) so quiet speech reaches Whisper at a good level
    private fun amplify(b: ByteArray, g: Double): ByteArray {
        if (g <= 1.05) return b
        val o = ByteArray(b.size)
        var i = 0
        while (i + 1 < b.size) {
            val v = (((b[i + 1].toInt() shl 8) or (b[i].toInt() and 255)).toShort().toInt() * g).toInt().coerceIn(-32768, 32767)
            o[i] = (v and 255).toByte(); o[i + 1] = ((v shr 8) and 255).toByte()
            i += 2
        }
        return o
    }

    private fun rms(b: ByteArray): Double {
        var sum = 0.0
        var i = 0
        val n = b.size / 2
        while (i < n) {
            val v = ((b[2 * i + 1].toInt() shl 8) or (b[2 * i].toInt() and 255)).toShort().toInt()
            sum += v.toDouble() * v
            i++
        }
        return if (n == 0) 0.0 else sqrt(sum / n)
    }

    // The sound thread. It cuts the sound into sentences by loudness (quiet for ~1.4 s = sentence over).
    private fun loop(rec: AudioRecord, wakeRec: Recognizer, cmdRec: Recognizer, liveRec: Recognizer) {
        var lastLive = ""
        var sleepSeen = false
        val buf = ByteArray(CHUNK)
        val pre = java.util.ArrayDeque<ByteArray>()
        val rawPre = java.util.ArrayDeque<ByteArray>()
        var deadChunks = 0; var deadTold = false
        val seg = ByteArrayOutputStream()
        val rawSeg = ByteArrayOutputStream()      // the untouched sound, for hearing his tone
        var inSeg = false; var loudRun = 0; var quiet = 0
        var floor = 60.0
        var speechLevel = 900.0        // how loud you usually are; she turns the volume up to match
        var wakeSeen = false
        var musicTick = 0; var musicOn = false
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (recOn || recFlush) {                      // he is recording: every sound is kept, nothing cuts him off
                    if (inSeg) { inSeg = false; speechOn = false; seg.reset(); rawSeg.reset(); pre.clear(); loudRun = 0 }
                    val piece = buf.copyOf(n)
                    recRaw.write(piece)
                    if (recRaw.size() >= REC_MAX || recFlush) {
                        val audio = recRaw.toByteArray(); recRaw.reset(); recOn = false; recFlush = false
                        main.post { onRecording(audio) }
                    }
                    continue
                }
                if (paused || mode == "off") {                // she is talking: her own sound is thrown away
                    inSeg = false; speechOn = false; loudRun = 0; quiet = 0; seg.reset(); wakeSeen = false; pre.clear()
                    // while she talks, her own sound is thrown away: only the orb tap stops her
                    continue
                }
                val raw = buf.copyOf(n)
                val level = rms(raw)
                if (mode == "awake") GlowView.mic = (level / 2500.0).coerceIn(0.0, 1.0).toFloat()
                if (callMode) {                                        // a microphone that gives pure silence is broken or blocked: say so
                    if (level < 2.0) deadChunks++ else { deadChunks = 0; deadTold = false }
                    if (deadChunks > 48 && !deadTold) { deadTold = true; main.post { say("error", "Your microphone is giving no sound") } }
                }
                if (++musicTick >= 25) { musicTick = 0; musicOn = Music.playing(act.applicationContext) }
                // with music or a video playing, only sound clearly above the room counts as you
                val loud = if (musicOn) level > maxOf(220.0, floor * 2.6 + 80) else if (mode == "awake") level > maxOf(65.0, floor * 1.5 + 25) else level > maxOf(90.0, floor * 1.7 + 35)
                if (loud) speechLevel = (speechLevel * 0.97 + level * 0.03).coerceIn(150.0, 9000.0)
                val gain = (4000.0 / speechLevel).coerceIn(1.0, 6.0)
                val chunk = amplify(raw, gain)
                if (!inSeg) {
                    floor = (floor * 0.95 + level * 0.05).coerceIn(30.0, 3000.0)
                    pre.addLast(chunk); while (pre.size > 8) pre.removeFirst()
                    rawPre.addLast(raw); while (rawPre.size > 8) rawPre.removeFirst()
                    if (loud) loudRun++ else loudRun = 0
                    if (loudRun >= 2) {
                        inSeg = true; speechOn = true; quiet = 0; wakeSeen = false
                        seg.reset(); rawSeg.reset(); for (c in pre) seg.write(c); for (c in rawPre) rawSeg.write(c)
                        if (mode == "rest") { wakeRec.reset(); for (c in pre) wakeRec.acceptWaveForm(c, c.size) }
                        if (mode == "awake") { sleepSeen = false; cmdRec.reset(); for (c in pre) cmdRec.acceptWaveForm(c, c.size); liveRec.reset(); lastLive = ""; for (c in pre) liveRec.acceptWaveForm(c, c.size) }
                        pre.clear()
                        if (mode == "awake") main.post { if (mode == "awake") say("hear", "") }
                    }
                } else {
                    seg.write(chunk); rawSeg.write(raw)
                    if (loud) quiet = 0 else quiet++
                    if (mode == "rest" && !wakeSeen) {
                        val j = if (wakeRec.acceptWaveForm(chunk, n)) wakeRec.result else wakeRec.partialResult
                        val t = try { val o = JSONObject(j); o.optString("partial", o.optString("text", "")) } catch (e: Exception) { "" }
                        if (t.split(" ").any { WAKE.matches(it) } || Regex("\\b(wake up|wake|come back|come here|come on|are you (there|awake|up|alive)|you (there|awake)|where are you|i'?m back|i need you|get up|rise and shine|talk to me|speak to me|say something)\\b").containsMatchIn(t)) wakeSeen = true      // no orb yet: it shows only when Whisper confirms her name
                    }
                    if (mode == "awake") {                               // live subtitles: what you say appears while you say it
                        val jl = if (liveRec.acceptWaveForm(chunk, n)) liveRec.result else liveRec.partialResult
                        val tl = try { val o = JSONObject(jl); o.optString("partial", o.optString("text", "")) } catch (e: Exception) { "" }.trim()
                        if (tl.isNotEmpty() && tl != lastLive) { lastLive = tl; main.post { say("live", tl) } }
                    }
                    if (mode == "awake" && !sleepSeen) {                // a short "go rest" is caught while you say it: she does not wait three seconds
                        val j = if (cmdRec.acceptWaveForm(chunk, n)) cmdRec.result else cmdRec.partialResult
                        val t = try { val o = JSONObject(j); o.optString("partial", o.optString("text", "")) } catch (e: Exception) { "" }
                        val ws = norm(t)
                        if (ws.isNotEmpty() && isSleep(ws)) sleepSeen = true
                    }
                    // the longer he has been talking, the longer she waits before she thinks he is done (a long thought has pauses in it)
                    val spoken = seg.size() / 32000
                    val endNeed = if (sleepSeen) 4 else if (spoken > 8) 18 else if (spoken > 4) 15 else 12      // like a recording: a pause to think does not end his turn
                    if (quiet >= endNeed || seg.size() >= MAX_PCM) {
                        val plain = rawSeg.toByteArray()
                        val audio = if (mode == "awake") level(plain) else seg.toByteArray()      // the whole turn levelled once, exactly like a recording
                        val heardName = wakeSeen
                        if (mode == "awake") main.post { say("liveend", "") }
                        inSeg = false; speechOn = false; loudRun = 0; quiet = 0; seg.reset(); wakeSeen = false; sleepSeen = false
                        if (audio.size >= MIN_PCM) main.post { onSentence(audio, heardName, plain) }
                        else main.post { if (mode == "rest") say("ignored", ""); kickCarry() }
                    }
                }
            }
        } catch (e: Exception) {
            main.post { say("error", "Microphone problem: " + (e.message ?: "unknown")) }
        } finally {
            try { rec.stop() } catch (e: Exception) { }
            try { rec.release() } catch (e: Exception) { }
            try { wakeRec.close() } catch (e: Exception) { }
            try { cmdRec.close() } catch (e: Exception) { }
            try { liveRec.close() } catch (e: Exception) { }
        }
    }

    // ---- one sentence has been heard -------------------------------------------

    private fun level(raw: ByteArray): ByteArray {
        var peak = 1; var i = 0
        while (i + 1 < raw.size) { val v = Math.abs(((raw[i + 1].toInt() shl 8) or (raw[i].toInt() and 255)).toShort().toInt()); if (v > peak) peak = v; i += 2 }
        return amplify(raw, (26000.0 / peak).coerceIn(1.0, 8.0))
    }

    private fun onSentence(audio: ByteArray, heardName: Boolean, plain: ByteArray) {
        if (mode == "off") return
        if (mode == "rest" && !heardName) return                // not for her: never sent anywhere
        val keys = keyList()
        if (keys.isEmpty()) { say("error", "Hearing needs a Groq key saved in Settings."); return }
        if (mode != "rest") say("process", "")
        main.removeCallbacks(flushTask)
        val wasRest = mode == "rest"
        inflight++
        whisperPool.execute {
            val heard = if (wasRest) null else toneEar(audio)
            if (!wasRest) keepAll = true
            val text = try { whisper(keys, audio) } catch (e: Exception) { null } finally { keepAll = false }
            if (!wasRest && text != null) setTone(plain, text, heard, 200L)   // never hold his words back for the tone
            main.post { gotText(text, wasRest) }
        }
    }

    // ---- recording: he taps, talks as long as he likes, taps again ----------------
    @Volatile private var recOn = false
    @Volatile private var recFlush = false
    private val recRaw = ByteArrayOutputStream()
    private val tonePool = Executors.newSingleThreadExecutor()
    @Volatile var tone = ""
        private set
    @Volatile private var toneAt = 0L

    // ---- a phone call: her ears are on for the whole of it, whatever the Always listening switch says ----
    @Volatile private var callMode = false

    fun startCall() {
        callMode = true; turnBusy = false; queued = null; recOn = false; recFlush = false
        main.removeCallbacks(busyTimeout); main.removeCallbacks(idleTask)
        if (!hasMic()) { say("error", "Allow the microphone so she can hear you"); askMic { startCall() }; return }
        OverlayService.instance?.refreshType()
        stopListening(); mode = "off"              // a fresh microphone: one opened in the background can stay silent
        keepCall()
    }

    fun keepCall() {
        if (!callMode) return
        if (!speaker.busy) paused = false                        // a lost "finished speaking" must never leave her deaf
        if (worker?.isAlive != true) {
            worker = null; running = false; mode = "off"
            ensureModel { beginListening() }
        } else if (mode != "awake") { mode = "awake"; say("awake", "") }
    }

    fun endCall() {
        if (!callMode) return
        callMode = false
        if (!wakeOn) { stopListening(); mode = "off"; say("off", "") }
    }

    fun recStart(): Boolean {
        if (!running || mode == "off") return false
        recRaw.reset(); paused = false
        if (mode == "rest") { mode = "awake"; Music.listening(act.applicationContext, true); say("awake", "") }
        main.removeCallbacks(idleTask); main.removeCallbacks(flushTask); carry = emptyList()
        recOn = true
        return true
    }

    @Volatile private var keepAll = false
    private val patient by lazy { http.newBuilder().callTimeout(150, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).writeTimeout(90, TimeUnit.SECONDS).build() }

    fun recStop() { if (recOn) { recFlush = true; recOn = false } }

    // the note about his voice, once, and only while it is fresh
    fun takeTone(): String { val t = if (System.currentTimeMillis() - toneAt < 60_000) tone else ""; tone = ""; return t }

    private fun toneEar(pcm: ByteArray) = if (pcm.size < 48000) null else tonePool.submit<String> { Tone.listen((prefs.getString("toneKey", "") ?: "").trim(), wav(pcm)) }

    private fun setTone(plain: ByteArray, text: String, heard: java.util.concurrent.Future<String>?, waitMs: Long = 6000L) {
        val measured = try { Tone.measure(act.applicationContext, plain, norm(text).size) } catch (e: Exception) { "" }
        val said = try { heard?.get(waitMs, TimeUnit.MILLISECONDS) ?: "" } catch (e: Exception) { "" }
        tone = listOf(measured, said).filter { it.isNotEmpty() }.joinToString(". ")
        toneAt = System.currentTimeMillis()
    }

    private fun onRecording(raw: ByteArray) {
        say("recdone", "")
        scheduleIdle()
        if (raw.size < MIN_PCM) { say("ignored", ""); return }
        val keys = keyList()
        if (keys.isEmpty()) { say("error", "Hearing needs a Groq key saved in Settings."); return }
        say("process", "")
        inflight++
        whisperPool.execute {
            var peak = 1
            var i = 0
            while (i + 1 < raw.size) { val v = Math.abs(((raw[i + 1].toInt() shl 8) or (raw[i].toInt() and 255)).toShort().toInt()); if (v > peak) peak = v; i += 2 }
            val audio = amplify(raw, (26000.0 / peak).coerceIn(1.0, 6.0))       // as loud as it can be without breaking
            val heard = toneEar(audio)
            keepAll = true
            val text = try { whisper(keys, audio) } catch (e: Exception) { null } finally { keepAll = false }
            if (text != null) setTone(raw, text, heard)
            main.post {
                inflight = maxOf(0, inflight - 1)
                if (text == null) say("error", "Hearing failed: " + whyFail)
                else if (text.isBlank()) say("ignored", "")
                else { if (lastLp < -0.5) say("unsure", ""); send(text.trim()) }
            }
        }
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

    // one or two Groq keys (the second one is used when the first has run out of energy)
    private fun keyList(): List<String> {
        val raw = (prefs.getString("groqKey", "") ?: "").trim()
        if (raw.isEmpty()) return emptyList()
        if (!raw.startsWith("[")) return listOf(raw)
        return try { val a = org.json.JSONArray(raw); (0 until a.length()).map { a.getString(it).trim() }.filter { it.isNotEmpty() } } catch (x: Exception) { emptyList() }
    }

    private val RETRY = "\u0000retry"

    @Volatile private var whyFail = ""
    @Volatile private var lastLp = 0.0          // how sure Whisper was about the last sentence (0 = sure, -1 = guessing)

    // tries every Groq key; if all of them fail she still hears you through the offline ears on the phone
    private fun whisper(keys: List<String>, pcm: ByteArray): String? {
        val sound = wav(pcm)
        whyFail = ""
        for (k in if (keepAll) keys + keys else keys) {
            val r = try { whisperOnce(k, sound) } catch (e: Exception) { whyFail = "network: " + (e.message ?: "no connection"); null }
            if (r != null && r != RETRY) return r
        }
        return offline(pcm)
    }

    // free-form offline listening with the model already on the phone (less exact than Whisper, but never silent)
    private fun offline(pcm: ByteArray): String? {
        val m = model ?: return null
        return try {
            val r = Recognizer(m, 16000f)
            val all = StringBuilder()                 // every piece it finishes is kept, not only the last one
            var at = 0
            while (at < pcm.size) {
                val part = pcm.copyOfRange(at, minOf(at + 8000, pcm.size)); at += part.size
                if (r.acceptWaveForm(part, part.size)) all.append(JSONObject(r.result).optString("text", "")).append(' ')
            }
            all.append(JSONObject(r.finalResult).optString("text", ""))
            val t = all.toString().replace(Regex("\\s+"), " ").trim()
            r.close()
            if (t.isEmpty()) "" else t
        } catch (e: Exception) { null }
    }

    // one short real test of a Groq key against the hearing service: answers in plain words
    fun testKey(key: String): String {
        return try {
            val silence = wav(ByteArray(16000))
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", "whisper-large-v3-turbo")
                .addFormDataPart("file", "t.wav", silence.toRequestBody("audio/wav".toMediaType())).build()
            val req = Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions").header("Authorization", "Bearer $key").post(body).build()
            http.newCall(req).execute().use { res ->
                val b = (res.body?.string() ?: "").take(160)
                if (res.isSuccessful) "ok" else "HTTP " + res.code + " " + b
            }
        } catch (e: Exception) { "no connection: " + (e.message ?: "unknown") }
    }

    // Groq Whisper writes down exactly what was said. "" means it was only noise; null means it failed.
    // Most accurate model first (large-v3), the faster one only when the first is out of allowance.
    // No priming prompt: a prompt makes Whisper invent its own words when the sound is unclear.
    private fun whisperOnce(key: String, sound: ByteArray): String? {
        var last: String? = RETRY
        for (model in listOf("whisper-large-v3", "whisper-large-v3-turbo")) {
            val r = whisperModel(key, sound, model)
            if (r != RETRY) return r
            last = r
        }
        return last
    }

    private fun whisperModel(key: String, sound: ByteArray, model: String): String? {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("language", "en")
            .addFormDataPart("temperature", "0")
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("file", "speech.wav", sound.toRequestBody("audio/wav".toMediaType()))
            .build()
        val req = Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer $key").post(body).build()
        (if (keepAll) patient else http).newCall(req).execute().use { res ->
            if (!res.isSuccessful) {
                val b = (res.body?.string() ?: "").take(120)
                whyFail = "Groq said " + res.code + (if (res.code == 401) " (key not accepted)" else if (res.code == 429) " (limit reached)" else "") + " " + b
                return RETRY
            }
            val j = JSONObject(res.body?.string() ?: return null)
            val segs = j.optJSONArray("segments")
            if (segs == null || segs.length() == 0) return j.optString("text", "").trim()
            // keep only the pieces Whisper is sure were really said: unsure pieces over a quiet background are the invented words
            val kept = StringBuilder(); var lpSum = 0.0; var lpN = 0
            for (k in 0 until segs.length()) {
                val s = segs.getJSONObject(k)
                val ns = s.optDouble("no_speech_prob", 0.0)
                val lp = s.optDouble("avg_logprob", 0.0)
                val cr = s.optDouble("compression_ratio", 1.0)
                if (keepAll) { if (ns > 0.8 && lp < -1.0) continue }      // a recording: every word stays, only dead silence goes
                else {
                    if (ns > 0.5 && lp < -0.6) continue
                    if (lp < -1.1) continue
                    if (cr > 2.4) continue
                }
                kept.append(s.optString("text", "")).append(' '); lpSum += lp; lpN++
            }
            lastLp = if (lpN > 0) lpSum / lpN else 0.0
            return kept.toString().replace(Regex("\\s+"), " ").trim()
        }
    }

    private fun norm(t: String): List<String> =
        t.lowercase().replace(Regex("[^a-z0-9' ]"), " ").split(" ").filter { it.isNotEmpty() }

    // finds her name and returns what is left; null if the name was not said
    private fun withoutWake(w: List<String>): List<String>? {
        if (w.size <= 4) {                                   // "wake up", "come back", "are you there": same as her name
            val m = Regex("^((hey|hi|hello|yo|oi|ok|okay|please|dummy|buddy|good morning|good evening|good afternoon|morning) )*(wake up|wake|come back|come here|come on|come over|are you (there|awake|up|alive)|you (there|awake|up)|where are you|where did you go|i'?m back|i need you|i want you|get up|rise and shine|talk to me|listen to me|speak to me|say something)( up| now| please| dummy)*").find(w.joinToString(" "))
            if (m != null) return w.drop(m.value.trim().split(" ").size)
        }
        for (i in 0 until minOf(4, w.size)) {
            if (WAKE.matches(w[i]) && w.subList(0, i).all { it in FILLER }) {
                var cut = i + 1
                return w.drop(cut)
            }
        }
        if (w.size >= 2 && WAKE.matches(w.last())) return w.dropLast(1)
        return null
    }

    // a sentence that stops on a hanging word ("tell me about", "what is the") is not finished
    private fun hanging(w: List<String>): Boolean {
        if (w.isEmpty()) return false
        if (w.last() in HANGING) return true
        return w.size <= 2 && w.first() in STARTERS && (w.size == 1 || w.last() == "me")
    }

    // words are waiting and you have gone quiet: send them soon
    private fun kickCarry() {
        if (carry.isNotEmpty() && !speechOn && inflight == 0 && mode == "awake") { main.removeCallbacks(flushTask); main.postDelayed(flushTask, 400) }
    }

    private fun gotText(text: String?, wasRest: Boolean) {
        inflight = maxOf(0, inflight - 1)
        if (mode == "off") return
        if (text == null) { say("error", "Hearing failed: " + (if (whyFail.isEmpty()) "no answer from Groq and the offline ears are not ready" else whyFail)); kickCarry(); return }
        var w = norm(text)
        if (w.isEmpty() || w.joinToString(" ") in PHANTOM || Regex("^[\\[(*].*[\\])*]$").matches((text ?: "").trim())) { say("ignored", ""); kickCarry(); return }
        if (isHerEcho(w)) { say("ignored", ""); kickCarry(); return }        // that was her own voice coming back through the mic
        if (lastLp < -0.5 && !wasRest) say("unsure", "")      // Whisper was guessing: she is told, so she checks before acting
        val shown = w.joinToString(" ")
        if (wasRest) {
            val after = withoutWake(w)
            if (after == null) { say("ignored", shown); return }          // false alarm: it was not her name
            mode = "awake"; Music.listening(act.applicationContext, true); say("awake", "")
            scheduleIdle()
            w = after
            if (w.isEmpty()) { send("dummy"); return }              // only her name: she reacts in her own way, not a fixed word
        } else {
            scheduleIdle()
            val after = withoutWake(w)
            if (after != null) w = after
            if (w.isEmpty()) { send("dummy"); return }
        }
        if (isSleep(w)) { goToSleep(w.any { it.startsWith("thank") }); return }
        val all = carry + w
        carry = emptyList()
        if (speechOn || inflight > 0) { carry = all; main.removeCallbacks(flushTask); return }      // you are still talking: she waits for you to finish
        val fast = if (MainActivity.instance != null) null else quick(all.joinToString(" "))                  // simple phone jobs are done here at once, no waiting for the brain
        if (fast != null) { main.removeCallbacks(flushTask); say("heard", all.joinToString(" ")); speaker.speak(fast, force = true); return }
        val unfinished = !text.trimEnd().let { it.endsWith(".") || it.endsWith("?") || it.endsWith("!") } && all.size >= 3
        if (hanging(all) || unfinished) {                                // "tell me about..." or a sentence with no ending: wait a little for the rest
            carry = all
            say("hear", all.joinToString(" "))
            main.removeCallbacks(flushTask); main.postDelayed(flushTask, if (hanging(all)) CARRY_MS else 450L)
            return
        }
        send(all.joinToString(" "))
    }

    // flashlight, volume, time, battery, open an app: done on the spot, even with the screen off
    private fun quick(raw: String): String? {
        val t = raw.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty() || t.split(" ").size > 12) return null
        val ctx = act.applicationContext
        fun has(p: String) = Regex(p).containsMatchIn(t)
        if (has("\\b(flash ?light|torch|flash)\\b") && has("\\b(on|off|out|turn|switch|put|kill|stop|use)\\b") && !has("\\b(what|why|how|who|photo|camera)\\b")) {
            val off = has("\\b(off|out|stop|kill|disable|close)\\b")
            return if (Powers.torch(ctx, !off)) (if (off) "Flashlight off." else "Flashlight on.") else "I could not reach the flashlight."
        }
        if (has("\\b(volume|louder|quieter|softer|mute|unmute)\\b") && !has("\\b(what|why|how|who)\\b")) {
            val n = Regex("(\\d{1,3})").find(t)?.value?.toIntOrNull()
            val lv = when {
                has("\\bunmute\\b") -> Powers.volume(ctx, "set", 40)
                has("\\b(mute|silence)\\b") -> Powers.volume(ctx, "mute", 0)
                has("\\b(max|maximum|full|loudest)\\b") -> Powers.volume(ctx, "max", 0)
                n != null && n <= 100 && has("\\b(to|at|set)\\b") -> Powers.volume(ctx, "set", n)
                has("\\b(down|lower|quieter|softer|less|reduce)\\b") -> Powers.volume(ctx, "down", 0)
                else -> Powers.volume(ctx, "up", 0)
            }
            return if (has("\\b(mute|silence)\\b") && !has("unmute")) "Muted." else "Volume is now $lv percent."
        }
        if (has("\\b(turn|switch|put|set|enable|disable|cut|kill|stop|start)\\b") && has("\\b(data|internet|wifi|wi fi|mobile data)\\b") && !has("\\b(what|why|how|who|usage|used|left|much|plan|bundle|balance|speed)\\b")) {
            val kind = if (has("\\b(wifi|wi fi)\\b")) "wifi" else "data"
            val on = !has("\\b(off|disable|cut|kill|stop)\\b")
            Powers.setData(ctx, kind, on) { msg -> main.post { speaker.speak(msg, force = true) } }
            return if (on) "Okay, turning it on." else "Okay, turning it off."
        }
        if (has("^(what time is it|what is the time|what s the time|what is the time now|tell me the time|what time is it now|time please)$")) {
            return "It is " + java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date()) + "."
        }
        if (has("\\bbattery\\b") && has("\\b(how|what|check|level|percent|left|status|much)\\b")) {
            val b = Powers.battery(ctx); val lv = b.optInt("level", -1)
            if (lv >= 0) return "Your battery is at $lv percent" + (if (b.optBoolean("charging")) " and charging." else ".")
        }
        if (has("^(?:(?:hey|ok|okay|please|dummy|buddy|can you|could you|would you|just|now) )*(leave|exit|quit|close|minimi[sz]e|hide) (the |this |your )?(app|dummy|window)( now| please)?$") || has("^(?:(?:please|dummy|buddy) )*(go (to )?(the )?home( screen)?|go home)$")) {
            MainActivity.instance?.leave(); return "Okay, I am on your home screen."
        }
        return null
    }

    private val SLEEP = Regex("^(ok(ay)? |alright |right |yeah |yes )?(please )?((dummy|buddy) )?(thanks |thank you )?(take (5|five)|go sleep|go and sleep|go and rest|go rest|rest up|rest yourself|have a rest|have a nap|take a nap|nap|take a (break|rest|breather)|take (ten|10)|go take (5|five)|get some sleep|go lie down|lie down|sleep tight|sleep well|night night|nighty night|sweet dreams|see you (tomorrow|soon)|talk (to you )?(later|tomorrow)|catch you later|ttyl|that'?ll be all|that will be all|that'?s it|that is it|off you go|run along|be gone|power (down|off)|switch off|turn off|shut down|sign off|log off|go quiet|go silent|stay quiet|be silent|silence|hush|go offline|go idle|chill out|that'?s enough|that is enough|enough for (today|now|tonight)|call it a day|i don'?t need you (now|anymore)|you'?re (done|dismissed|free to go)|you are (done|dismissed|free to go)|goodnight|good night|good bye|cheerio|peace out|i'?ll see you later|go off|go away now|go to sleep|sleep( now)?|stop listening|good ?night|goodbye|bye( bye)?|rest( now)?|go to rest|go away|go now|go|leave( now| me alone| me)?|you can go|you may go|that'?s all|that is all|i'?m done|we'?re done|enough|dismiss( yourself)?|disappear|hide|be quiet|quiet|shut up|stop|never ?mind|see you( later)?)( now| please| dummy| for now| thanks| thank you| away)?$")
    private val SLEEP_CORE = setOf("nap", "hush", "silent", "silence", "offline", "dismissed", "rest", "sleep", "leave", "away", "goodnight", "bye", "goodbye", "quiet", "stop", "enough", "hide", "disappear", "dismiss", "pause")
    private val SLEEP_VOCAB = SLEEP_CORE + setOf("ok", "okay", "alright", "right", "yeah", "yes", "please", "dummy", "buddy", "thanks", "thank", "you", "can", "may", "could", "should", "must", "need", "to", "go", "and", "a", "the", "bit", "little", "some", "get", "take", "five", "5", "now", "for", "today", "tonight", "just", "yourself", "listening", "talking", "me", "alone", "it", "good", "night", "shut", "up", "that's", "all", "done", "never", "mind", "see", "later", "your", "self", "off", "be", "now", "go")
    // "go rest", "you should rest now", "get some rest", "dummy go away please": any short sentence made only of these words
    // a real echo repeats her words in her order, soon after she spoke. A reply that only uses a few of her words ("why are you angry?") is YOU, not her.
    private fun isHerEcho(w: List<String>): Boolean {
        if (w.size < 4) return false
        val now = System.currentTimeMillis()
        for ((t, s) in speaker.recentSpoken) {
            if (now - t > 25000) continue
            val sw = norm(s); if (sw.size < 4) continue
            val pool = sw.toHashSet()
            if (w.count { it in pool }.toDouble() / w.size < 0.85) continue
            var best = 0                                   // longest run of words in a row that is the same
            val prev = IntArray(sw.size + 1)
            for (i in 1..w.size) { var diag = 0; for (j in 1..sw.size) { val tmp = prev[j]; prev[j] = if (w[i - 1] == sw[j - 1]) diag + 1 else 0; if (prev[j] > best) best = prev[j]; diag = tmp } }
            if (best >= 4 && best.toDouble() / w.size >= 0.7) return true
        }
        return false
    }

    // you cut her off (by voice or by tap): her mouth shuts now, the answer being written is dropped
    fun interrupt() {
        speaker.stop()
        paused = false
        main.post { say("interrupt", "") }
    }

    // an order to rest inside a longer sentence: "I would like you to take 5", "dummy, can you please take five?", "thank you and take 5"
    private val SLEEP_ORDER = Regex("\\b(take (5|five|ten|10)|go (to )?(sleep|rest|quiet|silent|offline)|go and (rest|sleep)|get some (rest|sleep)|have a (rest|nap)|take a (nap|break|rest|breather)|time (for you )?to (rest|sleep)|you can (rest|sleep|go|go now|leave)|you (may|should|must|need to) (rest|sleep|go)|stop listening|go away|be quiet|be silent|stay quiet|power (down|off)|switch off|turn off|shut down|sign off|log off|off you go|run along|that'?ll be all|that will be all|call it a day|sleep tight|night night|nighty night|good ?night)\\b")
    private val SLEEP_NOT = Regex("\\b(don'?t|do not|never|not|no|without|why|if|when|how|what)\\b|^(should|can|may|could|let|am|will) (i|me|we)\\b|\\b(i|we)('ll| will| am|'m| want to| need to| have to| going to)\\b.*\\b(take|go)\\b")
    private fun isSleep(w: List<String>): Boolean {
        if (w.isEmpty()) return false
        val s = w.joinToString(" ")
        // on a call only a clear goodbye ends it: "stop", "leave it" or "thank you" are just talk
        if (callMode) return Regex("^(ok(ay)? |alright )?(buddy )?(bye( bye)?|goodbye|good bye|hang up|end (the )?call|good ?night|talk (to you )?later)( buddy| now)?$").matches(s)
        if (w.size in 1..9 && (SLEEP.matches(s) || (w.all { it in SLEEP_VOCAB } && w.any { it in SLEEP_CORE }))) return true
        return w.size <= 20 && SLEEP_ORDER.containsMatchIn(s) && !SLEEP_NOT.containsMatchIn(s)
    }

    // "take five": she says goodbye and really rests until you say her name again
    private fun goToSleep(thanked: Boolean = false) {
        main.removeCallbacks(flushTask); main.removeCallbacks(idleTask)
        carry = emptyList(); queued = null
        turnBusy = true
        main.removeCallbacks(busyTimeout); main.postDelayed(busyTimeout, 20_000)
        mode = "rest"; Music.listening(act.applicationContext, false); say("wake", "")                  // the orb is gone before she says goodbye
        speaker.stop()
        say("heard", "take five")
        stamp()
        heard("take five")                       // the page writes its diary note
        if (MainActivity.instance == null) speaker.speak(if (thanked) "You're welcome. Say Buddy when you need me." else "Okay. Say Buddy when you need me.", force = true)
    }

    private fun flushCarry() {
        if (carry.isEmpty()) return
        if (speechOn || inflight > 0) return
        val c = carry.joinToString(" "); carry = emptyList()
        send(c)
    }

    private fun nativeAnswer(cmd: String) {
        nativeTaken = true
        main.removeCallbacks(ackCheck); main.removeCallbacks(answerCheck)
        val keys = keyList()
        whisperPool.execute {
            val reply = try { chat(keys, cmd) } catch (e: Exception) { null }
            main.post {
                if (reply.isNullOrBlank()) speaker.speak("Sorry, I lost my connection for a moment. Say that again.", force = true)
                else {
                    speaker.speak(reply, force = true)
                    memo.add(Pair(cmd, reply)); while (memo.size > 6) memo.removeAt(0)
                    MainActivity.instance?.runJs("window.dummyNativeTurn&&dummyNativeTurn(" + JSONObject.quote(cmd) + "," + JSONObject.quote(reply) + ")")
                }
                main.removeCallbacks(busyTimeout); turnBusy = false; scheduleIdle()
                val q = queued
                if (q != null) { queued = null; send(q) }
            }
        }
    }

    // a quick answer straight from the phone: short memory of her mind, the last few lines, the new sentence
    private fun chat(keys: List<String>, cmd: String): String? {
        val brain = (prefs.getString("brain", "") ?: "").ifBlank { "You are Buddy, a warm, sharp AI companion who lives in his phone. You are not the person you talk to." }
        val sys = brain + "\n\nNOW: " + java.text.SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", java.util.Locale.US).format(java.util.Date()) +
            "\nYou are heard out loud: one to three short plain spoken sentences, no markdown, no lists, no emoji. Never invent facts. Never say you will take five or rest. You are the phone backup: her main mind did not answer in time, so you cannot set reminders, alarms, timers or calls and you must never ask him what time for them; if he asks for one, say honestly that her main mind was slow and ask him to say it once more."
        val msgs = org.json.JSONArray().put(JSONObject().put("role", "system").put("content", sys))
        for (p in memo) { msgs.put(JSONObject().put("role", "user").put("content", p.first)); msgs.put(JSONObject().put("role", "assistant").put("content", p.second)) }
        msgs.put(JSONObject().put("role", "user").put("content", cmd))
        val body = JSONObject().put("model", "openai/gpt-oss-120b").put("messages", msgs).put("temperature", 0.35)
            .put("include_reasoning", false).put("reasoning_effort", "low").put("max_completion_tokens", 700).toString()
        for (key in keys) {
            val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions").header("Authorization", "Bearer $key")
                .post(body.toRequestBody("application/json".toMediaType())).build()
            http.newCall(req).execute().use { res ->
                if (res.code == 429 || res.code == 401) return@use
                if (!res.isSuccessful) return@use
                val j = JSONObject(res.body?.string() ?: return@use)
                val t = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "")?.trim() ?: ""
                if (t.isNotEmpty()) return t.replace(Regex("[*_`#>]"), "").replace(Regex("\\s+"), " ")
            }
        }
        return null
    }

    private fun send(cmd: String) {
        if (turnBusy) { queued = ((queued ?: "") + " " + cmd).trim(); return }
        turnBusy = true
        main.removeCallbacks(busyTimeout); main.postDelayed(busyTimeout, 90_000)
        say("heard", cmd)
        stamp(); lastCmd = cmd
        main.removeCallbacks(ackCheck); main.removeCallbacks(answerCheck)
        main.postDelayed(ackCheck, 7_000); main.postDelayed(answerCheck, 22_000)
        heard(cmd)
    }

    // ---- going to sleep, coming back --------------------------------------------

    private fun scheduleIdle() { main.removeCallbacks(idleTask); if (IDLE_SLEEP_MS > 0) main.postDelayed(idleTask, IDLE_SLEEP_MS) }

    private fun fallAsleep(quiet: Boolean) {
        if (callMode && quiet) return
        main.removeCallbacks(idleTask); main.removeCallbacks(flushTask)
        carry = emptyList(); queued = null
        if (mode == "awake") { mode = "rest"; Music.listening(act.applicationContext, false); say("wake", "") }
    }

    // the page says her answer is finished. rest = you told her to sleep.
    fun turnDone(rest: Boolean) {
        main.removeCallbacks(busyTimeout); main.removeCallbacks(ackCheck); main.removeCallbacks(answerCheck)
        turnBusy = false
        if (rest) { fallAsleep(false); return }
        scheduleIdle()
        val q = queued
        if (q != null) { queued = null; send(q) }
    }

    // a call was answered: she is awake and listening at once
    fun wakeUp() {
        if (!wakeOn || mode == "off") return
        if (mode == "rest") { mode = "awake"; Music.listening(act.applicationContext, true); say("awake", ""); scheduleIdle() }
    }

    // she must not hear herself: the microphone stays open but the sound is thrown away
    fun onSpeakStart() { paused = true }
    fun onSpeakEnd() { main.postDelayed({ if (!speaker.busy) paused = false }, if (RingActivity.live != null) 450L else 1100L) }   // on a call, his first words are not lost

    fun shutdown() {
        main.removeCallbacksAndMessages(null)
        stopListening()
        try { model?.close() } catch (e: Exception) { }
        model = null
    }
}
