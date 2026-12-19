package com.dummy.home

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.Build
import android.provider.MediaStore
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

// Music on his phone: browse the songs stored on it, play one in his own player, pause / next / back,
// say what is playing, and make other apps go quiet while she listens.
object Music {
    private var focus: AudioFocusRequest? = null

    fun permission() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    fun hasAccess(ctx: Context) = ctx.checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED

    private fun words(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), " ").split(" ").filter { it.length > 1 }

    private class Song(val id: Long, val title: String, val artist: String)

    private fun all(ctx: Context): List<Song> {
        val out = ArrayList<Song>()
        try {
            val c = ctx.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST),
                MediaStore.Audio.Media.IS_MUSIC + " != 0", null, MediaStore.Audio.Media.TITLE + " COLLATE NOCASE") ?: return out
            c.use { while (it.moveToNext()) out.add(Song(it.getLong(0), it.getString(1) ?: "", it.getString(2) ?: "")) }
        } catch (e: Exception) { }
        return out
    }

    // every word he said must be in the title or the artist; the shortest title wins
    private fun find(ctx: Context, q: String): List<Song> {
        val w = words(q).filter { it !in setOf("the", "a", "an", "song", "music", "track", "by", "some", "me", "for") }
        val songs = all(ctx)
        if (w.isEmpty()) return songs
        return songs.filter { s -> val h = words(s.title + " " + s.artist); w.all { x -> h.any { it.startsWith(x) || it == x } } }.sortedBy { it.title.length }
    }

    // "needs_access" asks the page to request the permission; otherwise a JSON list of titles
    fun list(ctx: Context, q: String): String {
        if (!hasAccess(ctx)) return "needs_access"
        val a = JSONArray()
        for (s in find(ctx, q).take(25)) a.put(JSONObject().put("t", s.title).put("a", s.artist))
        return a.toString()
    }

    // returns what she started: "Title by Artist", "needs_access", or "" when it is not on the phone
    fun play(ctx: Context, q: String): String {
        if (!hasAccess(ctx)) return openPlayer(ctx, q)            // no permission: still open his own music app and press play, never a video app
        // "play a song" / "play music": any song from the phone, picked at random
        val s = (if (words(q).isEmpty() || Regex("^(a |an |any |one |some |random )*(song|songs|music|track|tracks|something|anything)?$").matches(q.trim().lowercase())) all(ctx).randomOrNull() else find(ctx, q).firstOrNull()) ?: return ""
        val uri = android.content.ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, s.id)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // his own player first (a player app whose name says "music player"), never a video or streaming app
        try {
            val pm = ctx.packageManager
            val hs = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*"), 0)
            val pick = hs.firstOrNull { it.loadLabel(pm).toString().lowercase().replace(" ", "").contains("musicplayer") }
                ?: hs.firstOrNull { val l = it.loadLabel(pm).toString().lowercase(); !l.contains("youtube") && !l.contains("tiktok") && !l.contains("video") }
            if (pick != null) i.setPackage(pick.activityInfo.packageName)
        } catch (e: Exception) { }
        return try { ctx.startActivity(i); s.title + (if (s.artist.isNotBlank() && s.artist != "<unknown>") " by " + s.artist else "") } catch (e: Exception) { "" }
    }

    // without the audio permission: open the phone's music app and press play (it plays what it played last)
    private fun openPlayer(ctx: Context, q: String): String {
        if (q.isNotBlank() && words(q).any { it !in setOf("me", "a", "an", "any", "some", "song", "songs", "music", "one", "random") }) return "needs_access"
        return try {
            val i = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ key(ctx, KeyEvent.KEYCODE_MEDIA_PLAY) }, 1800)
            "your music"
        } catch (e: Exception) { "needs_access" }
    }

    private fun key(ctx: Context, code: Int): Boolean = try {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)); true
    } catch (e: Exception) { false }

    fun control(ctx: Context, cmd: String): Boolean = when (cmd) {
        "pause", "stop" -> key(ctx, KeyEvent.KEYCODE_MEDIA_PAUSE)
        "play", "resume" -> key(ctx, KeyEvent.KEYCODE_MEDIA_PLAY)
        "next" -> key(ctx, KeyEvent.KEYCODE_MEDIA_NEXT)
        "previous", "back" -> key(ctx, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        else -> false
    }

    // what is playing right now (the title only if he allowed notification access)
    fun now(ctx: Context): String {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val o = JSONObject().put("playing", am.isMusicActive)
        try {
            val msm = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val c = msm.getActiveSessions(ComponentName(ctx, NotifListener::class.java)).firstOrNull()
            val md = c?.metadata
            if (md != null) { o.put("title", md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: ""); o.put("artist", md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: "") }
        } catch (e: Exception) { }
        return o.toString()
    }

    fun playing(ctx: Context) = try { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive } catch (e: Exception) { false }

    // while she listens she asks other apps to lower (or pause) their sound; she lets go when she rests
    fun listening(ctx: Context, on: Boolean) {
        try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (on) {
                if (focus != null) return
                val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setWillPauseWhenDucked(false).setOnAudioFocusChangeListener { }.build()
                if (am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = r
            } else { focus?.let { am.abandonAudioFocusRequest(it) }; focus = null }
        } catch (e: Exception) { }
    }
}
