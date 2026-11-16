package com.mau.remote.wear

import android.content.Context
import org.json.JSONObject

/** The device the watch controls, picked in [WearActivity] and used by the tile too. */
data class Target(val id: String, val name: String, val kind: String)

/**
 * The watch's only link: messages to the phone app over the Wear Data Layer (see the phone's WatchRelay), through
 * [Link], which each watch module brings for its Play services (current on Wear OS, the 2016 API on Android Wear 1.x).
 * The phone answers /jr/list with /jr/devices, and a failed command with /jr/error.
 */
object Phone {
    const val LIST = "/jr/list"
    const val DEVICES = "/jr/devices"
    const val CMD = "/jr/cmd"
    const val ERROR = "/jr/error"
    const val ACCENT = "/jr/accent" // the phone's A.R.T. accent, "#RRGGBB"

    fun send(c: Context, path: String, data: ByteArray = ByteArray(0), onNoPhone: () -> Unit = {}) = Link.send(c, path, data, onNoPhone)

    fun key(c: Context, key: String, onNoPhone: () -> Unit = {}) = command(c, JSONObject().put("type", "key").put("key", key), onNoPhone)
    fun text(c: Context, text: String, onNoPhone: () -> Unit = {}) = command(c, JSONObject().put("type", "text").put("text", text), onNoPhone)

    private fun command(c: Context, j: JSONObject, onNoPhone: () -> Unit) {
        val t = target(c) ?: return
        send(c, CMD, j.put("target", t.id).toString().toByteArray(), onNoPhone)
    }

    private fun prefs(c: Context) = c.getSharedPreferences("watch", Context.MODE_PRIVATE)

    fun target(c: Context) = prefs(c).getString("target", null)?.let { JSONObject(it) }
        ?.let { Target(it.getString("id"), it.getString("name"), it.getString("kind")) }

    fun setTarget(c: Context, t: Target) =
        prefs(c).edit().putString("target", JSONObject().put("id", t.id).put("name", t.name).put("kind", t.kind).toString()).apply()

    /** The phone's last device list, so the screen isn't empty while it answers. */
    var Context.devices: String
        get() = prefs(this).getString("devices", "[]")!!
        set(v) = prefs(this).edit().putString("devices", v).apply()
}
