package com.dummy.home

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale

// Her voice. Uses the phone's own speech engine (free, no account).
// It picks the best English voice installed. "Change voice" tries the next one.
class Speaker(ctx: Context, private val onTalk: (Boolean) -> Unit) {
    private val prefs = ctx.getSharedPreferences("dummy", Context.MODE_PRIVATE)
    private var tts: TextToSpeech? = null
    private var ready = false
    private var voices: List<Voice> = emptyList()

    var on: Boolean
        get() = prefs.getBoolean("voiceOn", true)
        set(v) { prefs.edit().putBoolean("voiceOn", v).apply() }

    init {
        tts = TextToSpeech(ctx) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                voices = (t.voices ?: emptySet<Voice>())
                    .filter { it.locale.language == "en" && it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true }
                    .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.name })
                val saved = prefs.getString("voiceName", null)
                val pick = voices.firstOrNull { it.name == saved } ?: voices.firstOrNull()
                if (pick != null) t.voice = pick else t.language = Locale.US
                t.setPitch(1.05f)
                t.setSpeechRate(0.98f)
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { onTalk(true) }
                    override fun onDone(utteranceId: String?) { onTalk(false) }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) { onTalk(false) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { onTalk(false) }
                })
                ready = true
            }
        }
    }

    fun speak(text: String, force: Boolean = false) {
        val t = tts ?: return
        if (!ready || (!on && !force)) return
        val limit = minOf(900, TextToSpeech.getMaxSpeechInputLength() - 1)
        t.speak(text.take(limit), TextToSpeech.QUEUE_FLUSH, null, "dummy-" + System.nanoTime())
    }

    fun stop() { tts?.stop() }

    // tries the next English voice and says a short test line
    fun next(): String {
        val t = tts ?: return "Voice is not ready yet."
        if (!ready || voices.isEmpty()) return "No English voice found. Install Speech Services by Google from the Play Store."
        val i = (voices.indexOfFirst { it.name == t.voice?.name } + 1) % voices.size
        val v = voices[i]
        t.voice = v
        prefs.edit().putString("voiceName", v.name).apply()
        speak("Hi, this is how I sound.", force = true)
        return "Voice " + (i + 1) + " of " + voices.size
    }

    fun shutdown() { tts?.stop(); tts?.shutdown() }
}
