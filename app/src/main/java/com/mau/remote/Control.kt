package com.mau.remote

import android.content.Context
import android.view.KeyEvent
import org.json.JSONObject

/**
 * Pressing keys and sending text to a device, for the phone's remote screen and for the watch (through [WatchRelay]).
 * Blocking: call it off the main thread.
 */
object Control {
    /** What the watch calls "this phone": the phone's own Receiver. */
    const val SELF = "self"

    private val tvs = HashMap<String, Atv.Session>() // the TVs' key connections, by device id

    /** The TV's key connection (Google's remote protocol), opened on first use; the TV remote must be paired already. */
    @Synchronized
    fun tv(c: Context, p: Peer, onClosed: (Throwable?) -> Unit = {}): Atv.Session {
        if (!Atv.paired(c, p.host)) error("pair the TV remote in Joint Remote on the phone first")
        return tvs[p.id]?.takeIf { !it.closed } ?: Atv.Session(c.applicationContext, p.host, onClosed).also { tvs[p.id] = it }
    }

    @Synchronized
    fun forget(id: String) { tvs.remove(id)?.close() }

    // the TV gets real key presses through Google's own remote protocol; the others through their Receiver
    fun key(c: Context, p: Peer, k: String) = if (p.kind == "tv") tv(c, p).key(KEYS.getValue(k)) else Client.key(c, p, k)

    /** A command from the watch: {target: device id or [SELF], type: key|text, key | text}. */
    fun run(c: Context, j: JSONObject) {
        val target = j.getString("target")
        val type = j.getString("type")
        if (target == SELF) {
            val r = Receiver.running ?: error("switch on Joint Remote in the phone's Accessibility settings")
            val (status, answer) = if (type == "key") r.key(j.getString("key")) else r.text(j.getString("text"))
            if (status != 200) error(answer.optString("error"))
            return
        }
        val p = Me.peer(c, target) ?: error("not paired with this phone")
        if (type == "key") key(c, p, j.getString("key")) else Client.text(c, p, j.getString("text"))
    }

    val KEYS = mapOf(
        "up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN, "left" to KeyEvent.KEYCODE_DPAD_LEFT,
        "right" to KeyEvent.KEYCODE_DPAD_RIGHT, "center" to KeyEvent.KEYCODE_DPAD_CENTER, "back" to KeyEvent.KEYCODE_BACK,
        "home" to KeyEvent.KEYCODE_HOME, "volume_up" to KeyEvent.KEYCODE_VOLUME_UP, "volume_down" to KeyEvent.KEYCODE_VOLUME_DOWN,
        "mute" to KeyEvent.KEYCODE_VOLUME_MUTE, "play_pause" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        "next" to KeyEvent.KEYCODE_MEDIA_NEXT, "previous" to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    )
}
