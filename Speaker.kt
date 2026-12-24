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
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import java.util.Locale

// Her voice. Natural neural voices first (online, free). If they cannot be
// reached, she falls back to the phone's own speech engine, so she never goes silent.
class Speaker(private val ctx: Context, private val onTalk: (Boolean) -> Unit) {

    companion object {
        // Groq's human-sounding voices (free, but only about 100 short replies a day; after that she uses Ava)
        val ORPHEUS = listOf(
            "autumn" to "NATURAL - Autumn (real laughs, warm; limited per day)",
            "diana" to "NATURAL - Diana (real laughs, bright; limited per day)",
            "hannah" to "NATURAL - Hannah (real laughs, soft; limited per day)"
        )
        private val http = okhttp3.OkHttpClient.Builder().connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS).readTimeout(25, java.util.concurrent.TimeUnit.SECONDS).build()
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

    // the page is told the moment each piece really starts (with its length), and how loud she is right now
    @Volatile var onPart: (String, Int) -> Unit = { _, _ -> }
    @Volatile var onLevel: (Float) -> Unit = { }
    private var vis: android.media.audiofx.Visualizer? = null
    private var phoneText = ""
    val recentSpoken = java.util.concurrent.ConcurrentLinkedDeque<Pair<Long, String>>()     // what she said lately, so her own voice is never mistaken for his
    private fun remember(t: String) { recentSpoken.addLast(System.currentTimeMillis() to EdgeTts.DIRECTION.replace(t, " ")); while (recentSpoken.size > 8) recentSpoken.pollFirst() }
    @Volatile var currentText = ""                    // what she is saying right now (the ears use it so her own voice never interrupts her)

    private fun startVis(session: Int) {
        stopVis()
        try {
            val v = android.media.audiofx.Visualizer(session)
            v.captureSize = android.media.audiofx.Visualizer.getCaptureSizeRange()[0]
            v.setDataCaptureListener(object : android.media.audiofx.Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vz: android.media.audiofx.Visualizer?, wf: ByteArray?, rate: Int) {
                    if (wf == null || wf.isEmpty()) return
                    var s = 0.0
                    for (b in wf) { val x = (b.toInt() and 0xFF) - 128; s += x * x }
                    onLevel((Math.sqrt(s / wf.size) / 128.0).toFloat())
                }
                override fun onFftDataCapture(vz: android.media.audiofx.Visualizer?, fft: ByteArray?, rate: Int) { }
            }, android.media.audiofx.Visualizer.getMaxCaptureRate(), true, false)
            v.enabled = true
            vis = v
        } catch (e: Throwable) { vis = null }
    }
    private fun stopVis() { try { vis?.enabled = false; vis?.release() } catch (e: Throwable) { }; vis = null }

    // true from the moment she is asked to speak until the last sound ends
    @Volatile var busy = false

    // what went wrong last time, shown under the voice picker
    @Volatile var note: String = ""

    var on: Boolean
        get() = prefs.getBoolean("voiceOn", true)
        set(v) { prefs.edit().putBoolean("voiceOn", v).apply() }

    var voiceId: String
        get() = (prefs.getString("voiceId", "edge:en-US-AvaMultilingualNeural") ?: "edge:en-US-AvaMultilingualNeural").let {
            // the paid natural voice is gone: anyone who had picked it goes back to the Microsoft voice they chose before
            if (it.startsWith("orpheus:")) (prefs.getString("edgeVoice", "edge:en-US-AvaMultilingualNeural") ?: "edge:en-US-AvaMultilingualNeural") else it
        }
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
                    override fun onStart(utteranceId: String?) { if (utteranceId == lastUtt) { val t = phoneText; main.post { onPart(t, maxOf(700, t.trim().split(" ").size * 340)) } } }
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
        if (id.startsWith("edge:")) prefs.edit().putString("edgeVoice", id).apply()      // the Microsoft voice she falls back to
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
            if (fishReady() && !id.startsWith("phone")) {
                parts.add(Part(t, pool.submit<ByteArray?> { fish(t.take(700)) }))
            } else if (id.startsWith("edge:")) {
                val name = id.removePrefix("edge:")
                val f = pool.submit<ByteArray?> {
                    try { val b = EdgeTts.synth(t.take(700), name); note = ""; b }
                    catch (e: Exception) { note = "Natural voice could not be reached (" + (e.message ?: "unknown") + "), so she used the phone voice."; null }
                }
                parts.add(Part(t, f))
            } else if (id.startsWith("orpheus:")) {
                val voice = id.removePrefix("orpheus:")
                for (chunk in chunks(t, 130)) {
                    parts.add(Part(chunk, pool.submit<ByteArray?> { orpheus(chunk, voice) }))
                }
            } else parts.add(Part(t, null))
            pump()
        }
    }

    // pieces of at most n characters, cut at sentence ends, then commas, then spaces
    private fun chunks(t: String, n: Int): List<String> {
        val out = ArrayList<String>()
        var rest = t.trim()
        while (rest.length > n) {
            var cut = rest.take(n).lastIndexOfAny(charArrayOf('.', '!', '?'))
            if (cut < n / 3) cut = rest.take(n).lastIndexOfAny(charArrayOf(',', ';', ':'))
            if (cut < n / 3) cut = rest.take(n).lastIndexOf(' ')
            if (cut < 1) cut = n - 1
            out.add(rest.substring(0, cut + 1).trim()); rest = rest.substring(cut + 1).trim()
        }
        if (rest.isNotEmpty()) out.add(rest)
        return out
    }

    private var lastToast = 0L

    private fun groqKeys(): List<String> {
        val raw = (prefs.getString("groqKey", "") ?: "").trim()
        if (raw.isEmpty()) return emptyList()
        if (!raw.startsWith("[")) return listOf(raw)
        return try { val a = JSONArray(raw); (0 until a.length()).map { a.getString(it).trim() }.filter { it.isNotEmpty() } } catch (x: Exception) { emptyList() }
    }

    // her {directions} become Orpheus directions (it acts them as real sound); WORDS IN CAPITALS are shouted
    private fun forOrpheus(t: String): String {
        var s = Regex("\\{([^{}]{1,40})\\}").replace(t) { m ->
            val d = m.groupValues[1].trim().lowercase()
            when {
                d.startsWith("laugh") -> "[laughing] Haha!"
                d.startsWith("giggl") -> "[giggling] Hehe!"
                d.contains("sigh") -> "[exasperated sigh] Haah."
                Regex("^(pause|hold|beat|breath)").containsMatchIn(d) -> "..."
                d.contains("shout") || d.contains("scream") -> "[piercing shout]"
                else -> "[$d]"
            }
        }
        s = Regex("\\b[A-Z]{3,}\\b(?:[ ,.!?']+[A-Z]{2,}\\b)*").replace(s) { m ->
            if (m.value.trim() in setOf("USB", "GPS", "SMS", "PIN", "APK", "LTE", "PDF", "API", "WIFI", "FAQ", "CEO")) m.value else "[shouting] " + m.value.lowercase()
        }
        return s.take(200)
    }

    // ---- Fish Audio: the free developer model only. The model name is fixed, so nothing here can ever be billed ----
    private val FISH_MODEL = "s3-pro-free"
    @Volatile private var fishDownUntil = 0L
    fun fishKey(): String = prefs.getString("fishKey", "") ?: ""
    fun fishVoice(): String = prefs.getString("fishVoice", "") ?: ""
    var fishOn: Boolean
        get() = prefs.getBoolean("fishOn", true)
        set(v) { prefs.edit().putBoolean("fishOn", v).apply() }
    fun fishSave(key: String, voice: String) {
        if (key.isNotBlank()) prefs.edit().putString("fishKey", key.trim()).apply()
        prefs.edit().putString("fishVoice", voice.trim()).apply()
        fishDownUntil = 0L; note = ""; prepFiller()
    }
    fun fishClear() { prefs.edit().remove("fishKey").apply() }
    private fun fishReady() = fishOn && fishKey().isNotEmpty() && System.currentTimeMillis() >= fishDownUntil

    // her (directions) and {directions} become Fish's [tone cues]
    // Her (directions) become the cues Fish understands, tied to real behaviour. Unknown words pass through as they are:
    // Fish reads free descriptions too ("menacing, low voice"), which is how she can sound scary or tender.
    private val CUES = listOf(
        Regex("scream|shriek") to "screaming", Regex("shout|yell|roar|bellow|bark|snap") to "shouting",
        Regex("whisper|hushed|under (her|his) breath|hiss") to "whispering", Regex("giggl|titter|snicker") to "giggling",
        Regex("chuckl") to "chuckling", Regex("laugh|cackl|crack up|burst out") to "laughing",
        Regex("sigh|exhale|breathes out") to "sighing", Regex("groan|moan") to "groaning", Regex("gasp|startled|shocked") to "gasping",
        Regex("sob|weep") to "sobbing", Regex("cry|crying|tearful|tears") to "crying", Regex("pant|out of breath|breathless") to "panting",
        Regex("clears? (her |his )?throat|ahem") to "clearing throat", Regex("yawn") to "yawning", Regex("sniff") to "sniffing",
        Regex("scoff|snort|\\btut|roll(s)? (her |his )?eyes") to "scoffing", Regex("\\bhum(s|ming)?\\b") to "humming", Regex("\\bsing(s|ing)?\\b") to "singing",
        Regex("mutter|mumble|grumble") to "muttering", Regex("angry|furious|rage|\\bmad\\b|irritated|annoyed|fed up") to "angry",
        Regex("sad|\\bdown\\b|heartbroken|hurt|gloomy") to "sad", Regex("excited|thrilled|cheer|delighted|overjoyed") to "excited",
        Regex("scared|afraid|frightened|terrified|trembl|shaking|nervous") to "scared", Regex("worried|anxious|concerned") to "worried",
        Regex("surprised|amazed|astonished|wow") to "surprised", Regex("tired|sleepy|exhausted|weary") to "tired",
        Regex("soft|gentle|tender|warm|kind|comfort") to "soft tone", Regex("proud") to "proud", Regex("curious|intrigued") to "curious",
        Regex("sarcastic|dry|deadpan") to "sarcastic", Regex("playful|teasing|cheeky|mischievous") to "playful"
    )
    private fun cueOf(raw: String): String {
        val parts = raw.lowercase().split(Regex("\\s*(,| then | and |;)\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
        return parts.joinToString("") { p -> "[" + (CUES.firstOrNull { it.first.containsMatchIn(p) }?.second ?: p) + "]" }
    }
    private fun forFish(t: String): String {
        var s = EdgeTts.DIRECTION.replace(t) { m -> cueOf(m.groupValues[1].ifEmpty { m.groupValues[2] }) + " " }
        // a shout is shouted: the words right after a shouting cue, up to the end of that sentence, are capitals
        s = Regex("(\\[(?:shouting|screaming)\\]\\s*)([^.!?\\n]{1,80})").replace(s) { m -> m.groupValues[1] + m.groupValues[2].uppercase() }
        return s
    }

    private fun fish(text: String): ByteArray? {
        var why: String
        try {
            val j = JSONObject().put("text", forFish(text)).put("format", "mp3").put("mp3_bitrate", 128).put("normalize", true)
            if (RingActivity.live != null) j.put("latency", "balanced").put("chunk_length", 100)     // on a call: the sound starts sooner
            if (fishVoice().isNotEmpty()) j.put("reference_id", fishVoice())
            val req = okhttp3.Request.Builder().url("https://api.fish.audio/v1/tts")
                .header("Authorization", "Bearer " + fishKey()).header("model", FISH_MODEL)
                .post(okhttp3.RequestBody.create("application/json".toMediaTypeOrNull(), j.toString())).build()
            http.newCall(req).execute().use { res ->
                if (res.isSuccessful) { val b = res.body?.bytes(); if (b != null && b.size > 1000) { note = ""; return b }; why = "empty sound" }
                else {
                    why = when (res.code) {
                        401 -> "key not accepted"
                        402 -> "the free allowance is used up (no money was taken)"
                        429, 503 -> "Fish is busy or the free limit is reached"
                        else -> "Fish said " + res.code
                    }
                    if (res.code == 401 || res.code == 402 || res.code == 429) fishDownUntil = System.currentTimeMillis() + 5 * 60_000L   // stop trying for 5 minutes
                }
            }
        } catch (e: Exception) { why = e.message ?: "no connection" }
        note = "Fish voice not used: $why. She used her Microsoft voice for this."
        if (System.currentTimeMillis() - lastToast > 20000) {
            lastToast = System.currentTimeMillis()
            android.os.Handler(android.os.Looper.getMainLooper()).post { try { android.widget.Toast.makeText(ctx, "Fish voice failed: $why", android.widget.Toast.LENGTH_LONG).show() } catch (e: Exception) { } }
        }
        val back = (prefs.getString("edgeVoice", "edge:en-US-AvaMultilingualNeural") ?: "edge:en-US-AvaMultilingualNeural").removePrefix("edge:")
        return try { EdgeTts.synth(text.take(700), back) } catch (e: Exception) { null }
    }

    // the human voice; if Groq refuses for any reason she says why in the note and uses Ava for this piece
    private fun orpheus(text: String, voice: String): ByteArray? {
        var why = "no Groq key saved"
        for (key in groqKeys()) {
            try {
                val body = JSONObject().put("model", "canopylabs/orpheus-v1-english").put("input", forOrpheus(text)).put("voice", voice).put("response_format", "wav").toString()
                val req = okhttp3.Request.Builder().url("https://api.groq.com/openai/v1/audio/speech")
                    .header("Authorization", "Bearer $key")
                    .post(okhttp3.RequestBody.create("application/json".toMediaTypeOrNull(), body)).build()
                http.newCall(req).execute().use { res ->
                    if (res.isSuccessful) { val b = res.body?.bytes(); if (b != null && b.size > 1000) { note = ""; return b } else why = "empty sound" }
                    else {
                        val msg = try { JSONObject(res.body?.string() ?: "").getJSONObject("error").optString("message", "") } catch (x: Exception) { "" }
                        why = when {
                            res.code == 429 -> "the daily limit for this voice is used up"
                            res.code == 401 -> "key not accepted"
                            msg.contains("terms", true) -> "accept the model terms once on the Groq site (Playground, orpheus voice)"
                            else -> "Groq said " + res.code + (if (msg.isNotEmpty()) ": " + msg.take(120) else "")
                        }
                    }
                }
            } catch (e: Exception) { why = e.message ?: "no connection" }
        }
        note = "Natural voice not used: $why. She used your Microsoft voice for this."
        if (System.currentTimeMillis() - lastToast > 20000) {            // a pop-up, so the real reason can never be missed
            lastToast = System.currentTimeMillis()
            android.os.Handler(android.os.Looper.getMainLooper()).post { try { android.widget.Toast.makeText(ctx, "Natural voice failed: $why", android.widget.Toast.LENGTH_LONG).show() } catch (e: Exception) { } }
        }
        val back = (prefs.getString("edgeVoice", "edge:en-US-AvaMultilingualNeural") ?: "edge:en-US-AvaMultilingualNeural").removePrefix("edge:")
        return try { EdgeTts.synth(text.take(700), back) } catch (e: Exception) { null }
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

    private fun finishAll() { currentText = ""; busy = false; playing = false; onTalk(false) }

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
            val f = File(ctx.cacheDir, if (bytes.size > 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte()) "voice.wav" else "voice.mp3")
            f.writeBytes(bytes)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(f.path)
            mp.setOnCompletionListener { m -> stopVis(); try { m.release() } catch (e: Exception) { }; if (player === m) player = null; next(mine) }
            mp.setOnErrorListener { m, _, _ -> stopVis(); try { m.release() } catch (e: Exception) { }; if (player === m) player = null; next(mine); true }
            mp.prepare()
            player = mp
            stopFiller()
            mp.start()
            currentText = text; remember(text)
            onPart(text, mp.duration)                      // the sound is really playing now: subtitles and orb start now
            startVis(mp.audioSessionId)
        } catch (e: Exception) {
            note = "Could not play the voice (" + (e.message ?: "unknown") + "), so she used the phone voice."
            phonePart(text, mine)
        }
    }

    private fun phonePart(text: String, mine: Int) {
        stopFiller()
        val t = tts
        if (t == null || !ttsReady) { next(mine); return }
        val limit = minOf(900, TextToSpeech.getMaxSpeechInputLength() - 1)
        lastUtt = "dummy-" + System.nanoTime()
        phoneText = EdgeTts.DIRECTION.replace(text, " "); currentText = phoneText; remember(text)
        t.speak(EdgeTts.DIRECTION.replace(text, " ").take(limit), TextToSpeech.QUEUE_FLUSH, null, lastUtt)
    }

    // ---- thinking sounds: "mmm, let me think..." made ONCE in her own voice, kept on the phone, played the instant she is quiet ----
    private val fillTexts = mapOf(
        "think" to listOf("(thinking) Mmm...", "(thinking) Mmm, let me think...", "(thinking) Hmm... okay...", "(thinking) Mm, one second..."),
        "check" to listOf("(thinking) Hmm, let me check...", "(thinking) Let me look that up...", "(thinking) One sec, I'm checking...", "(thinking) Mm, let me see..."),
        "calc" to listOf("(thinking) Mm, let me work that out...", "(thinking) Hmm, doing the numbers...", "(thinking) Give me a second, calculating..."),
        "deep" to listOf("(thinking) Hmm... that's a good one...", "(thinking) Mm... let me think about that properly...", "(thinking) Hmm, give me a moment, sir...", "(thinking) Mmm... okay, let me think...")
    )
    private var filler: MediaPlayer? = null
    private val lastFill = HashMap<String, Int>()
    private fun fillDir() = File(ctx.filesDir, "filler").also { it.mkdirs() }
    fun prepFiller() {
        if (voiceId.startsWith("phone")) return
        pool.submit {
            try {
                val useFish = fishReady()
                val sig = "v2:" + (if (useFish) "fish:" + fishVoice() else "edge:" + voiceId)
                if (prefs.getString("fillSig", "") != sig) { fillDir().listFiles()?.forEach { it.delete() }; prefs.edit().putString("fillSig", sig).apply() }
                for ((kind, list) in fillTexts) for ((i, t) in list.withIndex()) {
                    val f = File(fillDir(), "f_${kind}_$i.mp3"); if (f.isFile && f.length() > 1000) continue
                    note = ""
                    val b = if (useFish) fish(t) else try { EdgeTts.synth(t.replace(Regex("\\(.*?\\)\\s*"), ""), voiceId.removePrefix("edge:")) } catch (e: Exception) { null }
                    if (b != null && b.size > 1000 && !note.startsWith("Fish voice not used")) f.writeBytes(b) else return@submit
                }
            } catch (e: Exception) { }
        }
    }
    // kind = what she is about to do: think, check (look up), calc, deep. The sound always fits the moment.
    fun filler(kind: String) {
        main.post {
            if (!on || busy) return@post
            val k = if (fillTexts.containsKey(kind)) kind else "think"
            val fs = (fillDir().listFiles()?.filter { it.length() > 1000 && it.name.startsWith("f_${k}_") } ?: emptyList()).sortedBy { it.name }
            if (fs.isEmpty()) return@post
            stopFiller(); remember("mmm hmm let me think check look that up work out calculating a good one moment sir one second okay see")
            val last = lastFill[k] ?: -1
            var i = (0 until fs.size).random(); if (fs.size > 1 && i == last) i = (i + 1) % fs.size; lastFill[k] = i
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                mp.setDataSource(fs[i].path)
                mp.setOnCompletionListener { m -> try { m.release() } catch (e: Exception) { }; if (filler === m) filler = null }
                mp.setOnErrorListener { m, _, _ -> try { m.release() } catch (e: Exception) { }; if (filler === m) filler = null; true }
                mp.prepare(); filler = mp; mp.start()
            } catch (e: Exception) { filler = null }
        }
    }
    private fun stopFiller() { try { filler?.release() } catch (e: Exception) { }; filler = null }

    private fun stopSound() {
        stopVis()
        try { player?.release() } catch (e: Exception) { }
        player = null
        tts?.stop()
    }

    fun stop() {
        main.post {
            stopFiller()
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
