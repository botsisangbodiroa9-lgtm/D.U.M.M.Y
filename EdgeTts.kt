package com.dummy.home

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

// Natural voices from Microsoft's free read-aloud service (the same one Edge uses).
// No key, no account. Returns the spoken reply as MP3 bytes.
object EdgeTts {
    private const val TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val VERSION = "143.0.3650.75"
    private const val GEC_VERSION = "2-143.0.3650.75"
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    // how far the phone clock is from Microsoft's clock, learned from a refused request
    @Volatile private var skewSeconds = 0L

    // Microsoft asks for a time-based code (version 2) with every connection
    private fun gec(): String = Gec.token(System.currentTimeMillis() / 1000 + skewSeconds)

    private fun stamp(): String {
        val f = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date()) + " GMT+0000 (Coordinated Universal Time)"
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    // She performs her speech: (directions) or {directions} are acted and never read, WORDS IN CAPITALS are shouted,
    // and stretched words (NOOOOT) are drawn out. Her own words decide the voice: every feeling word she writes adds to it.
    val DIRECTION = Regex("\\{([^{}]{1,40})\\}|(?<![A-Za-z0-9])\\(([A-Za-z][A-Za-z,'\\-]*(?: [A-Za-z,'\\-]+){0,5})\\)")
    private val NOT_SHOUT = setOf("USB", "GPS", "SMS", "PIN", "APK", "WIFI", "LTE", "FAQ", "CEO", "PDF", "API", "TV", "DJ", "UK", "USA", "OK", "AI", "ID", "PC")
    private class Style(val pitch: Int, val rate: Int, val vol: Int)
    private val PLAIN = Style(0, 6, 0)
    private val LOUD = Style(10, 10, 90)
    private class Feel(val rx: Regex, val pitch: Int, val rate: Int, val vol: Int)
    private val FEELS = listOf(
        Feel(Regex("shout|scream|yell|roar|bellow|furious|rage|loud|bark"), 6, 8, 90),
        Feel(Regex("panic|frantic|desperate|urgent|hurry|rush"), 12, 22, 40),
        Feel(Regex("angr|mad|snap|frustrat|irritat|annoy|fed up|escalat|rising|building|livid|sharp"), 6, 10, 45),
        Feel(Regex("firm|stern|serious|strict|command|demand"), -2, -4, 25),
        Feel(Regex("whisper|hushed|secret"), -4, -10, -45),
        Feel(Regex("low voice|lower|deep voice|murmur|mutter"), -8, -12, -30),
        Feel(Regex("soft|quiet|tender|gentle|sweet|kind|warm|caring"), -3, -8, -25),
        Feel(Regex("sorry|apolog|guilt|regret|plead|beg|forgive|ashamed|shy"), 4, -12, -20),
        Feel(Regex("brib|sly|mischiev|smirk|cheeky|tease|teasing|flirt"), 6, 4, -5),
        Feel(Regex("patient|calm|steady|slowly|easy|relaxed|soothing|reassur"), 0, -8, 0),
        Feel(Regex("energ|excit|happy|cheer|bright|eager|joy|playful|proud|enthusias|upbeat|encourag|motivat|hype|fired|pumped"), 8, 16, 22),
        Feel(Regex("tired|sleepy|exhaust|drain|weary|sad|hurt|breaking|broken|crying|sob|sorrow|defeat|swallow|heavy|lonely|grief|down"), -10, -26, -15),
        Feel(Regex("sarcas|dry|deadpan|bored|flat|unimpressed|monotone|eye roll"), -6, -8, -10),
        Feel(Regex("worr|nervous|scared|afraid|shaky|anxious|fear|trembl"), 8, 14, -10),
        Feel(Regex("slow|drawl|stretch"), 0, -16, 0),
        Feel(Regex("fast|quick|rapid|brisk|rushed"), 2, 16, 0)
    )
    private fun styleFor(d: String): Style? {
        if (Regex("normal|plain|neutral|back to").containsMatchIn(d) && FEELS.none { it.rx.containsMatchIn(d) }) return PLAIN
        var hit = false; var pi = PLAIN.pitch; var ra = PLAIN.rate; var vo = PLAIN.vol
        for (f in FEELS) if (f.rx.containsMatchIn(d)) { hit = true; pi += f.pitch; ra += f.rate; vo += f.vol }
        if (!hit) return null
        return Style(pi.coerceIn(-20, 20), ra.coerceIn(-45, 40), vo.coerceIn(-60, 100))
    }
    private fun pauseFor(d: String): Int = when {
        Regex("hold|long pause|silence|stunned|stares").containsMatchIn(d) -> 900
        Regex("short pause|brief|tiny|quick breath|catch").containsMatchIn(d) -> 350
        Regex("pause|beat|breath|swallow|gulp|stops|silent|waits").containsMatchIn(d) -> 500
        else -> 0
    }
    private fun sign(n: Int) = (if (n >= 0) "+" else "") + n
    private fun prosody(s: Style, t: String) = "<prosody pitch='" + sign(s.pitch) + "%' rate='" + sign(s.rate) + "%' volume='" + sign(s.vol) + "%'>" + esc(t) + "</prosody>"
    private val STRETCH = Regex("(\\p{L})\\1{2,}")

    private fun body(text: String): String {
        val sb = StringBuilder(); var pos = 0
        val base = Style((-2..2).random(), 6 + (-2..2).random(), 0)          // a tiny change each time, so she never sounds copy-pasted
        var style = base
        fun plainPiece(s: String) {
            val tokens = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }; if (tokens.isEmpty()) return
            val stretched = BooleanArray(tokens.size) { k -> STRETCH.containsMatchIn(tokens[k]) && tokens[k].count { it.isLetter() } >= 3 }
            val caps = BooleanArray(tokens.size) { k -> val w = tokens[k].filter { it.isLetter() }; (stretched[k] && w.all { it.isUpperCase() }) || (w.length >= 2 && w.all { it.isUpperCase() } && w !in NOT_SHOUT) }
            for (k in tokens.indices) if (caps[k] && !stretched[k] && tokens[k].count { it.isLetter() } < 3 && !(k > 0 && caps[k - 1]) && !(k < tokens.size - 1 && caps[k + 1])) caps[k] = false
            var k = 0
            while (k < tokens.size) {
                if (stretched[k]) {
                    // a drawn-out word: said once, slowly, with more weight for every extra letter
                    val extra = tokens[k].length - STRETCH.replace(tokens[k], "$1").length
                    val base = if (caps[k]) (if (style.vol >= LOUD.vol - 1) style else LOUD) else style
                    sb.append(prosody(Style((base.pitch + 4).coerceAtMost(20), (base.rate - 8 * extra).coerceAtLeast(-45), base.vol), STRETCH.replace(tokens[k], "$1").lowercase()))
                    k++; continue
                }
                var m = k; while (m < tokens.size && !stretched[m] && caps[m] == caps[k]) m++
                val run = tokens.subList(k, m).joinToString(" ") { if (caps[k]) it.lowercase() else it }
                sb.append(prosody(if (caps[k]) (if (style.vol > LOUD.vol - 1) style else LOUD) else style, run))
                k = m
            }
        }
        fun plain(s: String) {
            // "..." and long dashes are real pauses, line ends are small breaths
            val pieces = s.split(Regex("\\s*(?:\\.{2,}|\u2026|\u2014|\\s-\\s|\\n+)\\s*"))
            for ((n, piece) in pieces.withIndex()) {
                plainPiece(piece)
                if (n < pieces.size - 1 && piece.isNotBlank()) sb.append("<break time='" + (if (s.contains(Regex("\\.{2,}|\u2026"))) 420 else 240) + "ms'/>")
            }
        }
        for (m in DIRECTION.findAll(text)) {
            plain(text.substring(pos, m.range.first)); pos = m.range.last + 1
            val d = (m.groupValues[1].ifEmpty { m.groupValues[2] }).lowercase()
            when {
                d.startsWith("laugh") -> sb.append("<prosody pitch='+14%' rate='+22%' volume='+8%'>Ha, ha, ha!</prosody><break time='160ms'/>")
                d.startsWith("giggl") -> sb.append("<prosody pitch='+26%' rate='+28%' volume='+0%'>hee hee!</prosody><break time='120ms'/>")
                d.contains("sigh") -> sb.append("<break time='280ms'/><prosody pitch='-14%' rate='-32%' volume='-22%'>haah.</prosody><break time='360ms'/>")
                else -> { styleFor(d)?.let { style = it }; val p = pauseFor(d); if (p > 0) sb.append("<break time='" + p + "ms'/>") }
            }
        }
        plain(text.substring(pos))
        return if (sb.isEmpty()) "<prosody>" + esc(DIRECTION.replace(text, "")) + "</prosody>" else sb.toString()
    }

    fun synth(text: String, voice: String): ByteArray {
        try {
            return try { attempt(text, voice) } catch (x: Refused) { throw x } catch (x: Exception) { attempt(text, voice) }   // one quiet retry on a dropped connection
        } catch (e: Refused) {
            // a 403 often means the phone clock is off: copy Microsoft's clock and try once more
            val d = e.serverDate ?: throw Exception("service said 403")
            val server = try { java.util.Date.parse(d) / 1000 } catch (x: Exception) { throw Exception("service said 403") }
            skewSeconds = server - System.currentTimeMillis() / 1000
            try {
                return attempt(text, voice)
            } catch (e2: Refused) {
                throw Exception("service said " + e2.code)
            }
        }
    }

    private class Refused(val code: Int, val serverDate: String?) : Exception("service said $code")

    private fun attempt(text: String, voice: String): ByteArray {
        val audio = ByteArrayOutputStream()
        val latch = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        val failure = AtomicReference<Exception?>(null)
        val reqId = UUID.randomUUID().toString().replace("-", "")
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=" + TOKEN + "&ConnectionId=" + reqId +
            "&Sec-MS-GEC=" + gec() + "&Sec-MS-GEC-Version=" + GEC_VERSION
        val req = Request.Builder().url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()

        val socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(
                    "X-Timestamp:" + stamp() + "\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n" +
                        "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"
                )
                webSocket.send(
                    "X-RequestId:" + reqId + "\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:" + stamp() + "Z\r\nPath:ssml\r\n\r\n" +
                        "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'><voice name='" + voice + "'>" +
                        body(text) + "</voice></speak>"
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end")) {
                    finished.set(true)
                    webSocket.close(1000, null)
                    latch.countDown()
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val b = bytes.toByteArray()
                if (b.size < 2) return
                val headLen = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
                if (headLen + 2 > b.size) return
                val head = String(b, 2, headLen, Charsets.UTF_8)
                if (head.contains("Path:audio") && b.size > headLen + 2) {
                    audio.write(b, headLen + 2, b.size - headLen - 2)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failure.set(
                    if (response != null) Refused(response.code, response.header("Date"))
                    else Exception(t.message ?: "no connection")
                )
                latch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { latch.countDown() }
        })

        val inTime = latch.await(20, TimeUnit.SECONDS)
        socket.cancel()
        val bytes = audio.toByteArray()
        if (bytes.isEmpty() || !(finished.get() || inTime)) {
            throw failure.get() ?: Exception("no audio came back")
        }
        return bytes
    }
}
