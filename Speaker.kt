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
        get() = prefs.getString("voiceId", "edge:en-US-AriaNeural") ?: "edge:en-US-AriaNeural"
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
                    override fun onStart(utteranceId: String?) { onTalk(true) }
                    override fun onDone(utteranceId: String?) { if (utteranceId == lastUtt) { busy = false; onTalk(false) } }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) { if (utteranceId == lastUtt) { busy = false; onTalk(false) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { if (utteranceId == lastUtt) { busy = false; onTalk(false) } }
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

    fun speak(text: String, force: Boolean = false) {
        if (!on && !force) return
        val mine = ++gen
        busy = true
        stopSound()
        val id = voiceId
        if (id.startsWith("edge:")) {
            val clipped = text.take(900)
            Thread {
                try {
                    val bytes = EdgeTts.synth(clipped, id.removePrefix("edge:"))
                    note = ""
                    main.post { if (mine == gen) play(bytes, mine, clipped) }
                } catch (e: Exception) {
                    note = "Natural voice could not be reached (" + (e.message ?: "unknown") + "), so she used the phone voice."
                    main.post { if (mine == gen) phoneSpeak(clipped) }
                }
            }.start()
        } else {
            phoneSpeak(text)
        }
    }

    private fun play(bytes: ByteArray, mine: Int, fallbackText: String) {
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
            mp.setOnCompletionListener { m -> m.release(); if (player === m) player = null; if (mine == gen) busy = false; onTalk(false) }
            mp.setOnErrorListener { m, _, _ -> m.release(); if (player === m) player = null; if (mine == gen) busy = false; onTalk(false); true }
            mp.prepare()
            player = mp
            mp.start()
            onTalk(true)
        } catch (e: Exception) {
            note = "Could not play the voice (" + (e.message ?: "unknown") + "), so she used the phone voice."
            if (mine == gen) phoneSpeak(fallbackText)
        }
    }

    private fun phoneSpeak(text: String) {
        val t = tts
        if (t == null || !ttsReady) { busy = false; return }
        val limit = minOf(900, TextToSpeech.getMaxSpeechInputLength() - 1)
        lastUtt = "dummy-" + System.nanoTime()
        t.speak(text.take(limit), TextToSpeech.QUEUE_FLUSH, null, lastUtt)
    }

    private fun stopSound() {
        main.post {
            try { player?.release() } catch (e: Exception) { }
            player = null
        }
        tts?.stop()
    }

    fun stop() {
        gen++
        busy = false
        stopSound()
        onTalk(false)
    }

    fun shutdown() {
        gen++
        try { player?.release() } catch (e: Exception) { }
        tts?.stop(); tts?.shutdown()
    }
}
