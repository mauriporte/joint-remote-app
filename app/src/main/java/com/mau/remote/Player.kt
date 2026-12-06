package com.mau.remote

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The Global Player's local API for Joint Launcher's widget (contract v2: global-player-contract.md in the A.R.T. notes).
 * query(content://com.mau.remote.now/devices) = what's playing on this device and every paired one;
 * call("send", deviceId, {action}) presses play/pause/…/vis_lock there; call("watch") gets com.mau.remote.NOW_CHANGED
 * broadcasts while the screen is on. Signature permission only: the pairing secrets never leave Joint Remote.
 */
class Player : ContentProvider() {
    override fun onCreate(): Boolean {
        if (watchers(context!!).isNotEmpty()) Poller.start(context!!.applicationContext)
        Restorer.later(context!!) // every process start: rebinds the service if HyperOS killed it and left it "crashed"
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val m = MatrixCursor(COLUMNS)
        rows(context!!).forEach { r -> m.addRow(COLUMNS.map { r[it] }) }
        return m
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val c = context!!
        if (c.checkCallingPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) throw SecurityException("needs $PERMISSION")
        val caller = callingPackage
        return when (method) {
            "send" -> runCatching {
                if (extras?.getString("action")?.startsWith("launch") == true) android.util.Log.i("JointRemote", "Global Player: ${extras?.getString("action")} on $arg asked by $caller")
                send(c, arg ?: error("no device id"), extras?.getString("action") ?: error("no action")) }
                .fold({ Bundle().apply { putBoolean("ok", true) } }, { e -> Bundle().apply { putBoolean("ok", false); putString("error", e.message ?: e.toString()) } })
            "watch" -> { caller?.let { setWatchers(c, watchers(c) + it) }; Poller.start(c.applicationContext); Bundle().apply { putBoolean("ok", true) } }
            "unwatch" -> { caller?.let { setWatchers(c, watchers(c) - it) }; Bundle().apply { putBoolean("ok", true) } }
            in SPEAKER -> speaker(c, method, arg, extras)
            else -> throw IllegalArgumentException("unknown method $method")
        }
    }

    /** Luna PTT (frozen contract, ptt-joint-remote-interface.md): every answer has ok, error (if not ok) and reaction. */
    private fun speaker(c: Context, method: String, arg: String?, x: Bundle?): Bundle {
        val out = Bundle().apply { putBoolean("reaction", Ha.reaction(c)) }
        fun fail(e: String) = out.apply { putBoolean("ok", false); putString("error", e) }
        val origin = x?.getString("origin")
        when (method) {
            "audio_url" -> {
                val url = x?.getString("url") ?: return fail("no url")
                if (Uri.parse(url).scheme !in setOf("http", "https")) return fail("absolute http(s) URL only")
                val kind = x?.getString("kind") ?: "answer"
                if (kind !in setOf("answer", "music")) return fail("unknown kind $kind")
                val headers = x?.getBundle("headers")?.let { b -> b.keySet().mapNotNull { k -> b.getString(k)?.let { k to it } }.toMap() }
                Speaker.play(c, Uri.parse(url), kind, origin, headers)
            }
            "audio_clip" -> {
                val id = x?.getString("id") ?: return fail("no id")
                val m = Clips.manifest(c) ?: return fail(if (Ha.base(c) == null) "HA address unknown" else "clips not downloaded yet")
                if (Clips.pick(m, id, "en") == null) return fail("unknown clip")
                Speaker.play(c, Clips.source(c, id, x?.getString("lang") ?: Ha.lang()) ?: return fail("clip not cached"), "clip", origin)
            }
            "reaction" -> {
                // x, y, w, h (screen px): show it there (a launcher's empty area beside its button); without them, bottom centre
                val r = x?.takeIf { it.containsKey("x") && it.containsKey("y") && it.containsKey("w") && it.containsKey("h") }
                    ?.let { android.graphics.Rect(it.getInt("x"), it.getInt("y"), it.getInt("x") + it.getInt("w"), it.getInt("y") + it.getInt("h")) }
                    ?.takeIf { it.width() > 0 && it.height() > 0 }
                if (arg != "off") Receiver.running?.reaction?.apply {
                    place = r
                    from = x?.takeIf { r != null && it.containsKey("from_x") && it.containsKey("from_y") }?.let { android.graphics.Point(it.getInt("from_x"), it.getInt("from_y")) }
                }
                runCatching { Ha.react(arg ?: "off") }.onFailure { return fail(it.message ?: "bad state") }
            }
            "stop" -> Speaker.stop(c)
            "is_speaking" -> out.putBoolean("speaking", Speaker.playing)
        }
        return out.apply { putBoolean("ok", true) }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        const val PERMISSION = "com.mau.remote.permission.PLAYER"
        const val CHANGED = "com.mau.remote.NOW_CHANGED"
        val COLUMNS = arrayOf("id", "name", "kind", "state", "title", "artist", "app", "position", "duration", "updated_at", "art", "projectm", "vis_locked", "vis_preset", "has_flux_music", "has_projectm", "app_label", "vis_follow")
        private val SPEAKER = setOf("audio_url", "audio_clip", "reaction", "stop", "is_speaking")
        private val MEDIA = setOf("play", "pause", "play_pause", "next", "previous", "stop", "volume_up", "volume_down", "mute")
        private val LAUNCH = mapOf("launch_flux_music" to "flux_music", "launch_projectm" to "projectm")
        private val VIS = mapOf("vis_next" to "next", "vis_prev" to "prev", "vis_lock" to "lock", "vis_follow" to "follow",
            "vis_lock_on" to "lock on", "vis_lock_off" to "lock off", "vis_follow_on" to "follow on", "vis_follow_off" to "follow off") // set, not toggle: safe if a press ever arrives twice
        private val pool = Executors.newCachedThreadPool()

        /** One map per device, this one first, then the paired ones in the user's order; at most ~3 s in all. */
        fun rows(c: Context): List<Map<String, Any?>> {
            val self = pool.submit<JSONObject> { ProjectM.nowFields(c, runCatching { NowPlaying.json(c) }.getOrElse { JSONObject().put("state", "none") }) }
            val peers = Me.peers(c).filter { it.kind != "box" } // the ESP32 voice box is paired but isn't a player
                .map { p -> p to pool.submit<JSONObject> { Client.now(c, p) } }
            val deadline = System.currentTimeMillis() + 3000
            fun answer(f: java.util.concurrent.Future<JSONObject>, who: String) =
                runCatching { f.get((deadline - System.currentTimeMillis()).coerceAtLeast(0), TimeUnit.MILLISECONDS) }
                    .getOrElse { e -> f.cancel(true); android.util.Log.w("JointRemote", "Global Player: $who offline: ${(e.cause ?: e).let { it.message ?: it.toString() }}"); null }
            return listOf(row(Control.SELF, Me.name(c), "self", answer(self, "this device") ?: JSONObject().put("state", "none"))) +
                peers.map { (p, f) -> row(p.id, p.name, p.kind, answer(f, "${p.name} (${p.host})")) }
        }

        internal fun row(id: String, name: String, kind: String, j: JSONObject?): Map<String, Any?> {
            val pm = j?.optJSONObject("projectm")
            fun str(k: String) = j?.optString(k)?.takeIf { j.has(k) && !j.isNull(k) && it.isNotEmpty() }
            return mapOf(
                "id" to id, "name" to name, "kind" to kind, "state" to (if (j == null) "offline" else str("state") ?: "none"),
                "title" to str("title"), "artist" to str("artist"), "app" to str("app"),
                "position" to (j?.optLong("position") ?: 0L), "duration" to (j?.optLong("duration") ?: 0L),
                "updated_at" to j?.takeIf { it.has("updatedAt") && !it.isNull("updatedAt") }?.optLong("updatedAt"),
                "art" to str("art")?.substringAfter("base64,"), // contract: bare base64 JPEG
                "projectm" to (if (pm != null) 1 else 0),
                "vis_locked" to pm?.let { if (it.optBoolean("locked")) 1 else 0 },
                // the open projectM's, else its remembered setting (v6: also when projectM isn't open)
                // the open projectM's, else the remembered setting: "projectmFollow" (Android), or a top-level "follow" (the desktop apps)
                "vis_follow" to (pm?.optBoolean("follow") ?: listOf("projectmFollow", "follow").firstNotNullOfOrNull { k ->
                    j?.takeIf { it.has(k) && !it.isNull(k) }?.optBoolean(k) })?.let { if (it) 1 else 0 },
                "vis_preset" to pm?.optString("preset")?.takeIf { pm.has("preset") && !pm.isNull("preset") && it.isNotEmpty() },
                "has_flux_music" to (if (j?.optJSONObject("apps")?.optBoolean("flux_music") == true) 1 else 0),
                "app_label" to str("appLabel"),
                "has_projectm" to (if (j?.optJSONObject("apps")?.optBoolean("projectm") == true) 1 else 0),
            )
        }

        fun send(c: Context, id: String, action: String) {
            val vis = VIS[action]; val launch = LAUNCH[action]
            if (vis == null && launch == null && action !in MEDIA) error("unknown action $action")
            if (id == Control.SELF) {
                if (launch != null) { val (status, answer) = Apps.launch(c, launch); if (status != 200) error(answer.optString("error")); return }
                if (vis != null) return ProjectM.vis(c, vis)
                val (status, answer) = (Receiver.running ?: error("switch on Joint Remote in this device's Accessibility settings")).key(action)
                if (status != 200) error(answer.optString("error"))
                return
            }
            val p = Me.peer(c, id) ?: error("not paired with this device")
            when { vis != null -> Client.vis(c, p, vis); launch != null -> Client.launch(c, p, launch); else -> Client.key(c, p, action) } // the TV too: its Receiver drives the media session
        }

        private fun prefs(c: Context) = c.getSharedPreferences("player", Context.MODE_PRIVATE)
        fun watchers(c: Context): Set<String> = prefs(c).getStringSet("watchers", emptySet())!!.toSet()
        private fun setWatchers(c: Context, s: Set<String>) = prefs(c).edit().putStringSet("watchers", s).apply()
    }

    /** Every 10 s while the screen is on and someone watches: re-reads the rows, and tells the watchers when something changed. */
    private object Poller {
        @Volatile private var running = false

        fun start(c: Context) {
            if (running) return
            running = true
            Thread {
                var last: List<List<Any?>>? = null
                while (watchers(c).isNotEmpty()) {
                    if (c.getSystemService(PowerManager::class.java).isInteractive) runCatching {
                        val now = rows(c).map { r -> listOf(r["id"], r["state"], r["title"], r["projectm"], r["vis_locked"], r["vis_follow"]) }
                        // also on the first round: after an update or restart, widgets that last saw nothing refresh at once
                        if (now != last) watchers(c).forEach { c.sendBroadcast(Intent(CHANGED).setPackage(it)) }
                        last = now
                    }
                    Thread.sleep(10_000)
                }
                running = false
            }.apply { isDaemon = true; name = "GlobalPlayer" }.start()
        }
    }
}
