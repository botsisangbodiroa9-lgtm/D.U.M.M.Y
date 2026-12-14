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

    // She performs her speech: {directions} are acted and never read, WORDS IN CAPITALS are shouted.
    private val DIRECTION = Regex("\\{([^{}]{1,40})\\}")
    private val NOT_SHOUT = setOf("USB", "GPS", "SMS", "PIN", "APK", "WIFI", "LTE", "FAQ", "CEO", "PDF", "API", "TV", "DJ", "UK", "USA", "OK", "AI", "ID", "PC")
    private class Style(val pitch: Int, val rate: Int, val vol: Int)
    private val PLAIN = Style(0, 6, 0)
    private val LOUD = Style(12, 12, 90)
    private fun styleFor(d: String): Style? = when {
        Regex("shout|scream|yell|roar|bellow|furious|rage").containsMatchIn(d) -> LOUD
        Regex("panic|frantic|desperate").containsMatchIn(d) -> Style(14, 26, 40)
        Regex("angr|mad|snap|escalat|rising|building").containsMatchIn(d) -> Style(8, 14, 60)
        Regex("whisper|soft|quiet|tender|gentle|hushed").containsMatchIn(d) -> Style(-4, -10, -40)
        Regex("tired|slow|exhaust|drain|weary|hurt|sad|breaking|broken|crying|sob|sorrow|defeat|low|swallow").containsMatchIn(d) -> Style(-10, -28, -15)
        Regex("energ|excit|happy|cheer|bright|fast|eager|joy|playful").containsMatchIn(d) -> Style(8, 18, 10)
        Regex("calm|normal|plain|neutral|steady").containsMatchIn(d) -> PLAIN
        else -> null
    }
    private fun pauseFor(d: String): Int = when {
        Regex("hold|long pause|silence").containsMatchIn(d) -> 900
        Regex("pause|beat|breath|swallow|gulp|stops|silent").containsMatchIn(d) -> 500
        else -> 0
    }
    private fun prosody(s: Style, t: String) = "<prosody pitch='" + (if (s.pitch >= 0) "+" else "") + s.pitch + "%' rate='" + (if (s.rate >= 0) "+" else "") + s.rate + "%' volume='" + (if (s.vol >= 0) "+" else "") + s.vol + "%'>" + esc(t) + "</prosody>"

    private fun body(text: String): String {
        val sb = StringBuilder(); var pos = 0; var style = PLAIN
        fun plain(s: String) {
            val tokens = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }; if (tokens.isEmpty()) return
            val caps = BooleanArray(tokens.size) { k -> val w = tokens[k].filter { it.isLetter() }; w.length >= 2 && w.all { it.isUpperCase() } && w !in NOT_SHOUT }
            for (k in tokens.indices) if (caps[k] && tokens[k].count { it.isLetter() } < 3 && !(k > 0 && caps[k - 1]) && !(k < tokens.size - 1 && caps[k + 1])) caps[k] = false
            var k = 0
            while (k < tokens.size) {
                var m = k; while (m < tokens.size && caps[m] == caps[k]) m++
                val run = tokens.subList(k, m).joinToString(" ") { if (caps[k]) it.lowercase() else it }
                sb.append(prosody(if (caps[k]) (if (style.vol > LOUD.vol - 1) style else LOUD) else style, run))
                k = m
            }
        }
        for (m in DIRECTION.findAll(text)) {
            plain(text.substring(pos, m.range.first)); pos = m.range.last + 1
            val d = m.groupValues[1].lowercase()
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
