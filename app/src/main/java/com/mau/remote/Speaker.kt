package com.mau.remote

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Luna's answers and the stored clips, played in the background (PTT plan, section 6). It runs in Joint Remote's
 * process, which the always-on Receiver keeps alive: no window, no notification. It borrows the audio with
 * AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK and gives it back as soon as it ends, never plain GAIN: SendspinDroid mutes its
 * group member for a transient loss and stays in sync, but drops out of the group for a permanent one.
 * Every start and end goes to the launchers as com.mau.remote.SPEAKING (see [tell]).
 */
object Speaker {
    const val SPEAKING = "com.mau.remote.SPEAKING"
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    @Volatile var playing = false; private set
    @Volatile var url: String? = null; private set
    private var kind = "answer"
    private var origin: String? = null

    /** [source]: an http(s) URL or a cached file; [kind]: "answer", "clip" or "music"; [headers]: for that request only. */
    fun play(c: Context, source: Uri, kind: String, origin: String?, headers: Map<String, String>? = null) {
        val app = c.applicationContext
        main.post {
            end(app) // a new answer replaces the one playing
            this.kind = kind; this.origin = origin; url = source.toString()
            // the media stream for answers too: the assistant stream sits at 0 on some HyperOS phones (HyperOS won't let it be raised over
            // adb), and /ha/volume and the volume keys set the media one; SPEECH keeps it treated as speech
            val usage = AudioAttributes.USAGE_MEDIA
            val attrs = AudioAttributes.Builder().setUsage(usage)
                .setContentType(if (kind == "music") AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val mp = MediaPlayer()
            player = mp
            runCatching {
                mp.setAudioAttributes(attrs)
                if (headers.isNullOrEmpty()) mp.setDataSource(app, source) else mp.setDataSource(app, source, headers) // e.g. CF Access away from home; never stored
                mp.setOnPreparedListener {
                    if (player !== mp) return@setOnPreparedListener
                    val f = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
                    focus = f
                    app.getSystemService(AudioManager::class.java).requestAudioFocus(f) // plays even if refused: an answer must be heard
                    mp.start(); playing = true
                    Log.i("JointRemote", "speaker: $kind started ${origin?.let { "from $it" } ?: ""}") // with Ha's "ha: …" line, the delay on one clock
                    if (kind == "answer") Ha.react("answering")
                    tell(app, true)
                }
                mp.setOnCompletionListener { if (player === mp) end(app) }
                mp.setOnErrorListener { _, what, extra -> Log.w("JointRemote", "speaker: can't play $url ($what/$extra)"); if (player === mp) end(app); true }
                mp.prepareAsync()
            }.onFailure { Log.w("JointRemote", "speaker: can't open $source", it); end(app) }
        }
    }

    fun stop(c: Context) { val app = c.applicationContext; main.post { end(app) } }

    /** Releases the player and the audio focus; tells the launchers if something was playing. */
    private fun end(c: Context) {
        val was = playing
        player?.let { runCatching { it.release() } }
        player = null; playing = false; url = null
        focus?.let { c.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focus = null
        if (was) tell(c, false)
        if (was && Ha.reactionState == "answering") Ha.react("off")
    }

    /** By explicit component to every receiver of [SPEAKING] (HyperOS drops implicit ones); only PLAYER holders may receive it. */
    private fun tell(c: Context, speaking: Boolean) {
        val base = Intent(SPEAKING).putExtra("speaking", speaking).putExtra("kind", kind).apply { origin?.let { putExtra("origin", it) } }
        c.packageManager.queryBroadcastReceivers(Intent(SPEAKING), 0).forEach { r ->
            c.sendBroadcast(Intent(base).setClassName(r.activityInfo.packageName, r.activityInfo.name), Player.PERMISSION)
        }
    }

    /** The music stream's volume as 0–1 (answers follow it on phones and tablets). */
    fun volume(c: Context): Double = c.getSystemService(AudioManager::class.java).run {
        getStreamVolume(AudioManager.STREAM_MUSIC).toDouble() / getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    }

    fun setVolume(c: Context, level: Double) = c.getSystemService(AudioManager::class.java).run {
        setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(level.coerceIn(0.0, 1.0) * getStreamMaxVolume(AudioManager.STREAM_MUSIC)).toInt(), 0)
    }
}
