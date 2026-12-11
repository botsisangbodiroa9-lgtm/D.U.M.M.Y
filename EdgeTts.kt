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
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    // Microsoft asks for a time-based code with every connection
    private fun gec(): String {
        var secs = System.currentTimeMillis() / 1000 + 11644473600L
        secs -= secs % 300
        val ticks = (secs * 10_000_000L).toString()
        val sha = MessageDigest.getInstance("SHA-256").digest((ticks + TOKEN).toByteArray(Charsets.US_ASCII))
        return sha.joinToString("") { "%02X".format(it) }
    }

    private fun stamp(): String {
        val f = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date()) + " GMT+0000 (Coordinated Universal Time)"
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    fun synth(text: String, voice: String): ByteArray {
        val audio = ByteArrayOutputStream()
        val latch = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        val failure = AtomicReference<String?>(null)
        val reqId = UUID.randomUUID().toString().replace("-", "")
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=" + TOKEN + "&ConnectionId=" + reqId +
            "&Sec-MS-GEC=" + gec() + "&Sec-MS-GEC-Version=1-" + VERSION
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
                        "<prosody pitch='+0Hz' rate='+0%' volume='+0%'>" + esc(text) + "</prosody></voice></speak>"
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
                failure.set(if (response != null) "service said " + response.code else (t.message ?: "no connection"))
                latch.countDown()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { latch.countDown() }
        })

        val inTime = latch.await(20, TimeUnit.SECONDS)
        socket.cancel()
        val bytes = audio.toByteArray()
        if (bytes.isEmpty() || !(finished.get() || inTime)) {
            throw Exception(failure.get() ?: "no audio came back")
        }
        return bytes
    }
}
