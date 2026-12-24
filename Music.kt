package com.dummy.home

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

// only what her ears need: is something else making sound, and ask it to lower while she listens
object Music {
    private var focus: AudioFocusRequest? = null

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
