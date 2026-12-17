package com.dummy.home

import android.content.Context
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.TimeUnit

// Small updates: when only her page changed (most changes), the app fetches just index.html and orb.html (about 50 KB)
// from the newest release, not the whole app. A new APK is only needed when the phone-side code changes.
object PageUpdate {
    private const val BASE = "https://github.com/botsisangbodiroa9-lgtm/dummy-releases/releases/latest/download/"
    private val http = OkHttpClient.Builder().callTimeout(40, TimeUnit.SECONDS).build()
    @Volatile private var checking = false

    private fun dir(c: Context) = File(c.filesDir, "page").also { it.mkdirs() }

    // the build number the installed app was made with, read from its own bundled page
    private fun bundled(c: Context): Int = try {
        val t = c.assets.open("index.html").bufferedReader().readText()
        Regex("build (\\d+)</div>").find(t)?.groupValues?.get(1)?.toInt() ?: 0
    } catch (e: Exception) { 0 }

    fun have(c: Context): Int = try { File(dir(c), "version").readText().trim().toInt() } catch (e: Exception) { 0 }

    // serves the newer downloaded page if there is one, otherwise the page inside the app
    fun loader(c: Context): WebViewAssetLoader {
        val assets = WebViewAssetLoader.AssetsPathHandler(c)
        val own = bundled(c)
        return WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.PathHandler { path ->
            val f = File(dir(c), path)
            if ((path == "index.html" || path == "orb.html") && have(c) > own && f.isFile && f.length() > 5000) {
                try { WebResourceResponse("text/html", "utf-8", FileInputStream(f)) } catch (e: Exception) { assets.handle(path) }
            } else assets.handle(path)
        }).build()
    }

    // asks for the version number (a few bytes); downloads the two files only when it is newer. done() runs after a new page is saved.
    fun check(c: Context, done: () -> Unit) {
        if (checking) return
        checking = true
        Thread {
            try {
                val latest = http.newCall(Request.Builder().url(BASE + "pageversion.txt").build()).execute().use { r ->
                    if (!r.isSuccessful) return@use 0
                    (r.body?.string() ?: "").trim().toIntOrNull() ?: 0
                }
                if (latest > maxOf(have(c), bundled(c))) {
                    val d = dir(c)
                    val idx = get(BASE + "index.html")
                    val orb = get(BASE + "orb.html")
                    if (idx != null && orb != null && idx.length > 50000 && idx.contains("</html>") && orb.contains("</html>")) {
                        File(d, "index.html.tmp").writeText(idx); File(d, "orb.html.tmp").writeText(orb)
                        File(d, "index.html.tmp").renameTo(File(d, "index.html")); File(d, "orb.html.tmp").renameTo(File(d, "orb.html"))
                        File(d, "version").writeText(latest.toString())          // written last: a half-done download is never used
                        done()
                    }
                }
            } catch (e: Exception) { } finally { checking = false }
        }.start()
    }

    private fun get(url: String): String? = http.newCall(Request.Builder().url(url).build()).execute().use { r ->
        if (r.isSuccessful) r.body?.string() else null
    }
}
