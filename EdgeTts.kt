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

    // her sounds: {laugh} {giggle} {sigh} {shout} written in her words become real changes in the voice:
    // a laugh is quick and bright, a giggle higher, a sigh slow and low with a breath of silence, a shout is loud and sharp until the end of the piece
    private val SOUND = Regex("\\{(laugh|giggle|sigh|shout)\\}")
    private fun body(text: String): String {
        val sb = StringBuilder(); var pos = 0; var shout = false
        fun plain(s: String) {
            val t = s.trim(); if (t.isEmpty()) return
            sb.append(if (shout) "<prosody pitch='+12%' rate='+12%' volume='+90%'>" + esc(t) + "</prosody>"
                      else "<prosody pitch='+0Hz' rate='+6%' volume='+0%'>" + esc(t) + "</prosody>")
        }
        for (m in SOUND.findAll(text)) {
            plain(text.substring(pos, m.range.first)); pos = m.range.last + 1
            when (m.groupValues[1]) {
                "laugh" -> sb.append("<prosody pitch='+14%' rate='+22%' volume='+8%'>Ha, ha, ha!</prosody><break time='160ms'/>")
                "giggle" -> sb.append("<prosody pitch='+26%' rate='+28%' volume='+0%'>hee hee!</prosody><break time='120ms'/>")
                "sigh" -> sb.append("<break time='280ms'/><prosody pitch='-14%' rate='-32%' volume='-22%'>haah.</prosody><break time='360ms'/>")
                "shout" -> shout = true
            }
        }
        plain(text.substring(pos))
        return if (sb.isEmpty()) "<prosody>" + esc(SOUND.replace(text, "")) + "</prosody>" else sb.toString()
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
