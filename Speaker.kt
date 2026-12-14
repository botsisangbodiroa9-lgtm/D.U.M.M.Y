package com.dummy.home

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

// Her voice. Natural neural voices first (online, free). If they cannot be
// reached, she falls back to the phone's own speech engine, so she never goes silent.
class Speaker(private val ctx: Context, private val onTalk: (Boolean) -> Unit) {

    companion object {
        val EDGE = listOf(
            "en-US-AriaNeural" to "Aria - US woman, expressive",
            "en-US-JennyNeural" to "Jenny - US woman, friendly",
            "en-US-AvaMultilingualNeural" to "Ava - US woman, very natural",
            "en-US-EmmaMultilingualNeural" to "Emma - US woman, calm",
            "en-US-MichelleNeural" to "Michelle - US woman, soft",
            "en-US-AnaNeural" to "Ana - young girl",
            "en-GB-SoniaNeural" to "Sonia - British woman",
            "en-GB-LibbyNeural" to "Libby - British woman, light",
            "en-GB-MaisieNeural" to "Maisie - British girl",
            "en-ZA-LeahNeural" to "Leah - South African woman",
            "en-NG-EzinneNeural" to "Ezinne - Nigerian woman",
            "en-KE-AsiliaNeural" to "Asilia - Kenyan woman",
            "en-AU-NatashaNeural" to "Natasha - Australian woman",
            "en-IN-NeerjaNeural" to "Neerja - Indian woman",
            "en-US-AndrewMultilingualNeural" to "Andrew - US man, natural",
            "en-US-BrianMultilingualNeural" to "Brian - US man, calm",
            "en-ZA-LukeNeural" to "Luke - South African man"
        )
    }

    private val prefs = ctx.getSharedPreferences("dummy", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null
    @Volatile private var gen = 0
    @Volatile private var lastUtt = ""

    // true from the moment she is asked to speak until the last sound ends
    @Volatile var busy = false

    // what went wrong last time, shown under the voice picker
    @Volatile var note: String = ""

    var on: Boolean
        get() = prefs.getBoolean("voiceOn", true)
        set(v) { prefs.edit().putBoolean("voiceOn", v).apply() }

    var voiceId: String
        get() = (prefs.getString("voiceId", "edge:en-US-AvaMultilingualNeural") ?: "edge:en-US-AvaMultilingualNeural").let { if (it.startsWith("orpheus:")) "edge:en-US-AvaMultilingualNeural" else it }
        set(v) { prefs.edit().putString("voiceId", v).apply() }

    init {
        // the phone's own voice, used as the backup
        tts = TextToSpeech(ctx) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                val best = (t.voices ?: emptySet<Voice>())
                    .filter { it.locale.language == "en" && it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true }
                    .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.name })
                    .firstOrNull()
                if (best != null) t.voice = best else t.language = Locale.US
                t.setPitch(1.05f)
                t.setSpeechRate(0.98f)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { }
                    override fun onDone(utteranceId: String?) { if (utteranceId == lastUtt) { val g = gen; main.post { next(g) } } }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) { }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { if (utteranceId == lastUtt) { val g = gen; main.post { next(g) } } }
                })
                ttsReady = true
            }
        }
    }

    fun listJson(): String {
        val a = JSONArray()
        for ((name, label) in EDGE) a.put(JSONObject().put("id", "edge:$name").put("label", label))
        a.put(JSONObject().put("id", "phone").put("label", "Phone voice (works offline, more robotic)"))
        return a.toString()
    }

    fun pick(id: String) {
        voiceId = id
        note = ""
        speak("Hi, this is how I sound.", force = true)
    }

    // ---- speaking in pieces: the first sentence plays while the rest is still being written ----
    private class Part(val text: String, val fut: java.util.concurrent.Future<ByteArray?>?)
    private val parts = java.util.ArrayDeque<Part>()          // main thread only
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
    private var playing = false
    private var ended = true

    // starts a new thing to say (anything she was saying is cut off)
    fun begin(force: Boolean = false) {
        main.post {
            if (!on && !force) return@post
            gen++
            parts.clear(); playing = false; ended = false; busy = true
            stopSound()
            onTalk(true)
        }
    }

    // adds the next piece; every piece is turned into sound at once, so there is no gap between pieces
    fun part(text: String) {
        main.post {
            val t = text.trim()
            if (t.isEmpty() || !busy || ended) return@post
            val id = voiceId
            if (id.startsWith("edge:")) {
                val name = id.removePrefix("edge:")
                val f = pool.submit<ByteArray?> {
                    try { val b = EdgeTts.synth(t.take(700), name); note = ""; b }
                    catch (e: Exception) { note = "Natural voice could not be reached (" + (e.message ?: "unknown") + "), so she used the phone voice."; null }
                }
                parts.add(Part(t, f))
            } else parts.add(Part(t, null))
            pump()
        }
    }

    // no more pieces are coming
    fun end() {
        main.post {
            if (!busy) return@post
            ended = true
            if (!playing && parts.isEmpty()) finishAll()
        }
    }

    fun speak(text: String, force: Boolean = false) { begin(force); part(text); end() }

    private fun finishAll() { busy = false; playing = false; onTalk(false) }

    private fun pump() {
        if (playing) return
        val p = parts.poll()
        if (p == null) { if (ended) finishAll(); return }
        playing = true
        val mine = gen
        if (p.fut == null) { phonePart(p.text, mine); return }
        Thread {
            val b = try { p.fut.get(25, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { null }
            main.post { if (mine == gen) { if (b == null) phonePart(p.text, mine) else playBytes(b, mine, p.text) } }
        }.start()
    }

    private fun next(mine: Int) { if (mine == gen) { playing = false; pump() } }

    private fun playBytes(bytes: ByteArray, mine: Int, text: String) {
        try {
            val f = File(ctx.cacheDir, "voice.mp3")
            f.writeBytes(bytes)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(f.path)
            mp.setOnCompletionListener { m -> m.release(); if (player === m) player = null; next(mine) }
            mp.setOnErrorListener { m, _, _ -> m.release(); if (player === m) player = null; next(mine); true }
            mp.prepare()
            player = mp
            mp.start()
        } catch (e: Exception) {
            note = "Could not play the voice (" + (e.message ?: "unknown") + "), so she used the phone voice."
            phonePart(text, mine)
        }
    }

    private fun phonePart(text: String, mine: Int) {
        val t = tts
        if (t == null || !ttsReady) { next(mine); return }
        val limit = minOf(900, TextToSpeech.getMaxSpeechInputLength() - 1)
        lastUtt = "dummy-" + System.nanoTime()
        t.speak(text.replace(Regex("\\{(laugh|giggle|sigh|shout)\\}"), " ").take(limit), TextToSpeech.QUEUE_FLUSH, null, lastUtt)
    }

    private fun stopSound() {
        try { player?.release() } catch (e: Exception) { }
        player = null
        tts?.stop()
    }

    fun stop() {
        main.post {
            gen++
            parts.clear(); playing = false; ended = true
            val was = busy
            busy = false
            stopSound()
            if (was) onTalk(false)
        }
    }

    fun shutdown() {
        gen++
        try { player?.release() } catch (e: Exception) { }
        tts?.stop(); tts?.shutdown()
        pool.shutdownNow()
    }
}
