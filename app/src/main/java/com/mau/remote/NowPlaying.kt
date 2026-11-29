package com.mau.remote

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Only here so Android lets us read the media sessions (getActiveSessions needs an enabled notification listener).
 * Enable it once with: adb shell cmd notification allow_listener com.mau.remote/com.mau.remote.NowListener
 */
class NowListener : NotificationListenerService()

/** What's playing on this device, for the signed {"type":"now"} command (the PC's media widget polls it). */
object NowPlaying {
    /** The session "now" reports: the playing one first, else the first one (the same pick as Joint Launcher's NowPlaying). */
    fun session(c: Context): MediaController? {
        val sessions = runCatching {
            c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c, NowListener::class.java))
        }.getOrElse { error("notification access is off for Joint Remote: adb shell cmd notification allow_listener com.mau.remote/com.mau.remote.NowListener") }
        // an app with an idle session (Telegram's: state NONE) isn't a player; nor is a stopped one with nothing loaded
        val real = sessions.filter { val st = it.playbackState?.state
            st != null && st != PlaybackState.STATE_NONE && !(st == PlaybackState.STATE_STOPPED && it.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).isNullOrEmpty()) }
        return real.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: real.firstOrNull()
    }

    /**
     * Play/pause, next and previous for that same session, through its own transport controls, so a paused player
     * resumes even when it isn't the one Android would send media keys to. False when there's no session to press.
     */
    fun press(c: Context, key: String): Boolean {
        val s = runCatching { session(c) }.getOrNull() ?: return false
        val t = s.transportControls
        when (key) {
            "play_pause" -> if (s.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
            "play" -> t.play()
            "pause" -> t.pause()
            "stop" -> t.stop()
            "next" -> t.skipToNext()
            "previous" -> t.skipToPrevious()
            else -> return false
        }
        return true
    }

    // "state" is the session's own PlaybackState, never inferred; "none" means no media session at all
    fun json(c: Context): JSONObject {
        val s = session(c) ?: return JSONObject().put("state", "none")
        val st = s.playbackState
        val md = s.metadata
        val state = when (st?.state) {
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING -> "playing"
            PlaybackState.STATE_PAUSED -> "paused"
            null, PlaybackState.STATE_NONE -> "none"
            else -> "stopped"
        }
        // lastPositionUpdateTime is on the uptime clock: turn it into wall-clock ms so the PC can extrapolate
        val updatedAt = st?.lastPositionUpdateTime?.takeIf { it > 0 }?.let { System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it) }
        return JSONObject()
            .put("app", s.packageName)
            .put("appLabel", runCatching { c.packageManager.getApplicationInfo(s.packageName, 0).loadLabel(c.packageManager).toString() }.getOrNull() ?: JSONObject.NULL)
            .put("title", md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE))
            .put("artist", md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))
            .put("state", state)
            .put("position", (st?.position ?: 0) / 1000)
            .put("duration", ((md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0).coerceAtLeast(0)) / 1000)
            .put("updatedAt", updatedAt ?: JSONObject.NULL)
            .put("art", art(md) ?: JSONObject.NULL)
    }

    /** The cover, at most 256 px and JPEG 80, as a data URL: small enough to send every couple of seconds. */
    private fun art(md: MediaMetadata?): String? {
        val b = md?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON) ?: return null
        val scale = minOf(1f, 256f / maxOf(b.width, b.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true) else b
        val out = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
