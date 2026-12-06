package com.mau.remote

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.PixelFormat
import android.media.AudioManager
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket

/**
 * The companion's receiving side on the TV, tablet and phone. It lives in an accessibility service because that's the
 * only way to type into another app's text field and press Back/Home (and, on Android 13+, the D-pad), and because
 * Android keeps it running without a notification. You switch it on in Settings > Accessibility.
 *
 * It serves HTTP on [PORT] and announces itself on the network as [SERVICE] for the other devices to find.
 *   POST /pair/start   shows a 6-digit code on this screen
 *   POST /pair/finish  {id, name, kind, code} → {id, name, kind, secret}; the code works once, for a minute, 3 tries
 *   POST /cmd          signed (see Auth): {type: key, key} | {type: text, text} | {type: link, url, from} | {type: now} → what's playing
 *   /ha/…              Home Assistant's art_player, with its own Bearer token (see Ha)
 */
class Receiver : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val verifier = Auth.Verifier()
    private var server: ServerSocket? = null
    private var nsd: NsdManager.RegistrationListener? = null
    private var overlay: TextView? = null
    var reaction: Reaction? = null; private set // Luna's visual reaction (see Reaction)
    @Volatile private var code: String? = null
    @Volatile private var codeUntil = 0L
    @Volatile private var tries = 0

    override fun onServiceConnected() {
        running = this
        reaction = Reaction(this)
        val s = ServerSocket(PORT).also { server = it }
        Thread {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                Thread { runCatching { c.use(::handle) } }.start()
            }
        }.start()
        announce()
        Music.start(this) // the music sharing for Flux Music / projectM lives here: this service is always running
        Clips.refresh(this, force = true) // Luna's stored recordings and reaction videos, if HA's address is known
        Ha.discover(this) // else find HA on the network, then download them
    }

    override fun onDestroy() {
        running = null
        reaction?.remove(); reaction = null
        Music.stop()
        runCatching { server?.close() }
        nsd?.let { runCatching { getSystemService(NsdManager::class.java).unregisterService(it) } }
        hideOverlay()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    private fun announce() {
        val info = NsdServiceInfo().apply {
            serviceName = Me.name(this@Receiver); serviceType = SERVICE; port = PORT
            setAttribute("id", Me.id(this@Receiver)); setAttribute("kind", Me.kind(this@Receiver))
        }
        nsd = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i("JointRemote", "announced as ${i.serviceName}") }
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.w("JointRemote", "announcing failed: $e") }
            override fun onServiceUnregistered(i: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) = Unit
        }
        getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, nsd)
    }

    // ---- HTTP ----

    private fun handle(c: Socket) {
        c.soTimeout = 10_000
        val input = BufferedReader(InputStreamReader(c.getInputStream()))
        val (method, path) = (input.readLine() ?: return).split(" ").let { it.getOrNull(0).orEmpty() to it.getOrNull(1).orEmpty() }
        val headers = HashMap<String, String>()
        while (true) {
            val line = input.readLine() ?: break
            if (line.isEmpty()) break
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':', "").trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..20_000) return reply(c, 413, err("too big").toString())
        val body = CharArray(length).also { var n = 0; while (n < length) { val r = input.read(it, n, length - n); if (r < 0) break; n += r } }.concatToString()
        val from = (c.inetAddress as? java.net.Inet4Address)?.hostAddress.orEmpty() // where the sender is, to answer it later
        val (status, answer) = runCatching {
            if (path.startsWith("/ha/")) return@runCatching Ha.handle(this, method, path.substringBefore('?'), headers, body, c.inetAddress) // HA's own token, never /cmd
            if (method != "POST") return@runCatching 405 to err("POST only")
            when (path) {
                "/pair/start" -> pairStart()
                "/pair/finish" -> pairFinish(JSONObject(body), from)
                "/cmd" -> {
                    val peer = Me.peer(this, headers["x-id"].orEmpty()) ?: return@runCatching 401 to err("not paired")
                    val time = headers["x-time"]?.toLongOrNull() ?: 0
                    if (!verifier.ok(peer.secret, method, path, time, headers["x-nonce"].orEmpty(), body, headers["x-sig"].orEmpty(), System.currentTimeMillis()))
                        return@runCatching 401 to err("bad signature or clock")
                    if (from.isNotEmpty() && peer.host != from) Me.save(this, peer.copy(host = from)) // the router may have moved it
                    command(peer, JSONObject(body))
                }
                else -> 404 to err("not found")
            }
        }.getOrElse { 400 to err(it.message ?: "bad request") }
        reply(c, status, answer.toString())
    }

    private fun reply(c: Socket, status: Int, json: String) {
        val b = json.toByteArray()
        c.getOutputStream().apply {
            write("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(b); flush()
        }
    }

    private fun err(msg: String) = JSONObject().put("error", msg)
    private fun ok() = 200 to JSONObject().put("ok", true)

    // ---- pairing ----

    @Synchronized
    private fun pairStart(): Pair<Int, JSONObject> {
        // a new code at most every 5 s: 3 tries per code then makes guessing take days, with the code flashing on screen
        if (SystemClock.elapsedRealtime() < codeUntil - 55_000) return 429 to err("wait a moment")
        val n = String.format("%06d", (Auth.random(4).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xFF) } % 1_000_000))
        code = n; codeUntil = SystemClock.elapsedRealtime() + 60_000; tries = 0
        showOverlay("Joint Remote pairing code\n$n", 60_000)
        return ok()
    }

    @Synchronized
    private fun pairFinish(j: JSONObject, from: String): Pair<Int, JSONObject> {
        val want = code
        if (want == null || SystemClock.elapsedRealtime() > codeUntil) return 403 to err("no code on screen: start pairing again")
        if (j.getString("code") != want) {
            if (++tries >= 3) { code = null; hideOverlay() }
            return 403 to err("wrong code")
        }
        code = null; hideOverlay()
        val secret = Auth.random(32)
        Me.save(this, Peer(j.getString("id"), j.getString("name"), j.optString("kind"), secret, from))
        return 200 to JSONObject().put("id", Me.id(this)).put("name", Me.name(this)).put("kind", Me.kind(this)).put("secret", Auth.b64(secret))
    }

    // ---- commands ----

    private fun command(from: Peer, j: JSONObject): Pair<Int, JSONObject> = when (j.getString("type")) {
        "key" -> key(j.getString("key"))
        "text" -> text(j.getString("text"))
        "link" -> link(j.getString("url"), from.name)
        "vis" -> j.getString("vis").let { w -> if (w in ProjectM.WORDS) { ProjectM.vis(this, w); ok() } else 400 to err("unknown visualizer action") }
        "launch" -> { android.util.Log.i("JointRemote", "launch ${j.optString("app")} asked by ${from.name}"); Apps.launch(this, j.getString("app")) }
        // still answers when the media can't be read (notification access off): the device stays in the Global Player
        "now" -> 200 to ProjectM.nowFields(this, runCatching { NowPlaying.json(this) }.getOrElse { JSONObject().put("state", "none").put("error", it.message) })
        else -> 400 to err("unknown command")
    }

    internal fun key(k: String): Pair<Int, JSONObject> {
        val audio = getSystemService(AudioManager::class.java)
        // the session "now" reports, through its own controls; Android's media key only if we can't see the sessions
        fun media(code: Int) {
            val name = when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "play_pause"; KeyEvent.KEYCODE_MEDIA_NEXT -> "next"; KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
                KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"; KeyEvent.KEYCODE_MEDIA_STOP -> "stop"; else -> "previous"
            }
            if (!NowPlaying.press(this, name)) { audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }
        }
        val global = mapOf("back" to GLOBAL_ACTION_BACK, "home" to GLOBAL_ACTION_HOME, "recents" to GLOBAL_ACTION_RECENTS, "notifications" to GLOBAL_ACTION_NOTIFICATIONS)
        // D-pad as a system action only exists from Android 13 (on the TV the sender uses Google's remote protocol instead)
        val dpad = if (Build.VERSION.SDK_INT >= 33) mapOf("up" to GLOBAL_ACTION_DPAD_UP, "down" to GLOBAL_ACTION_DPAD_DOWN,
            "left" to GLOBAL_ACTION_DPAD_LEFT, "right" to GLOBAL_ACTION_DPAD_RIGHT, "center" to GLOBAL_ACTION_DPAD_CENTER) else emptyMap()
        when (k) {
            in global -> performGlobalAction(global.getValue(k))
            in dpad -> performGlobalAction(dpad.getValue(k))
            "volume_up" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "volume_down" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            "play_pause" -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> media(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous" -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "play" -> media(KeyEvent.KEYCODE_MEDIA_PLAY)
            "pause" -> media(KeyEvent.KEYCODE_MEDIA_PAUSE)
            "stop" -> media(KeyEvent.KEYCODE_MEDIA_STOP)
            else -> return 501 to err("this device can't press $k")
        }
        return ok()
    }

    /** Puts the text into the field that has focus, replacing what's there. */
    internal fun text(t: String): Pair<Int, JSONObject> {
        // the active window first, then the others (split screen, pop-ups)
        val field = (listOfNotNull(rootInActiveWindow) + windows.mapNotNull { it.root })
            .firstNotNullOfOrNull { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { f -> f.isEditable } }
            ?: return 409 to err("no text field has focus: tap one first")
        val done = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t) })
        return if (done) ok() else 409 to err("the field didn't take the text")
    }

    /** Copies the link (Android 10+ only stops background apps reading the clipboard, not writing it) and offers to open it. */
    private fun link(url: String, from: String): Pair<Int, JSONObject> {
        val uri = Uri.parse(url)
        if (uri.scheme !in setOf("http", "https")) return 400 to err("only http(s) links")
        main.post { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Link from $from", url)) }
        // Google TV doesn't show app notifications, and elsewhere they may be switched off: then an on-screen message
        if (Me.kind(this) != "tv" && getSystemService(NotificationManager::class.java).areNotificationsEnabled()) notifyLink(uri, from)
        else showOverlay("Link from $from copied\n$url", 6_000)
        return ok()
    }

    private fun notifyLink(uri: Uri, from: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("links", "Links from your devices", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(this, 0, Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(uri.hashCode(), Notification.Builder(this, "links")
            .setSmallIcon(R.drawable.ic_link)
            .setContentTitle("Link from $from, copied")
            .setContentText(uri.toString())
            .setContentIntent(open)
            .setAutoCancel(true)
            .build())
    }

    // ---- on-screen message (accessibility overlays need no extra permission) ----

    private fun showOverlay(text: String, ms: Long) = main.post {
        removeOverlay()
        val v = TextView(this).apply {
            this.text = text; textSize = 22f; gravity = Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt()); setBackgroundColor(0xE0202020.toInt()); setPadding(48, 32, 48, 32)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = 80 }
        getSystemService(WindowManager::class.java).addView(v, lp)
        overlay = v
        main.postDelayed({ if (overlay === v) removeOverlay() }, ms)
    }

    /** Allow / Deny over whatever is on screen (Home Assistant pairing): true, false, or null after [ms]. Blocks: never on the main thread. */
    fun confirm(question: String, allow: String, deny: String, ms: Long): Boolean? {
        val done = java.util.concurrent.CountDownLatch(1)
        val yes = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
        var box: android.view.View? = null
        main.post {
            val wm = getSystemService(WindowManager::class.java)
            fun close(ok: Boolean) { yes.set(ok); box?.let { runCatching { wm.removeView(it) } }; box = null; done.countDown() }
            fun button(t: String, fill: Int, ok: Boolean) = android.widget.Button(this).apply {
                text = t; setTextColor(0xFFFFFFFF.toInt()); textSize = 18f
                background = android.graphics.drawable.GradientDrawable().apply { setColor(fill); cornerRadius = 40f }
                setOnClickListener { close(ok) }
            }
            val pad = (24 * resources.displayMetrics.density).toInt()
            val v = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad)
                background = android.graphics.drawable.GradientDrawable().apply { setColor(0xF0202020.toInt()); cornerRadius = 48f }
                addView(TextView(this@Receiver).apply { text = question; textSize = 20f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER })
                addView(android.widget.LinearLayout(this@Receiver).apply {
                    gravity = Gravity.CENTER; setPadding(0, pad, 0, 0)
                    addView(button(deny, 0xFF3A3A3C.toInt(), false), android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = pad / 2 })
                    addView(button(allow, Accent.color(this@Receiver), true), android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = pad / 2 })
                })
            }
            val lp = WindowManager.LayoutParams(
                (minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) * 0.9).toInt(), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.CENTER }
            runCatching { wm.addView(v, lp); box = v }.onFailure { done.countDown() }
            main.postDelayed({ if (box === v) { box?.let { runCatching { wm.removeView(it) } }; box = null; done.countDown() } }, ms) // timeout: null
        }
        done.await(ms + 2_000, java.util.concurrent.TimeUnit.MILLISECONDS)
        return yes.get()
    }

    private fun hideOverlay() = main.post(::removeOverlay)
    private fun removeOverlay() {
        overlay?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        overlay = null
    }

    companion object {
        const val PORT = 8733
        const val SERVICE = "_jointremote._tcp"
        @Volatile var running: Receiver? = null; private set // for the watch pressing keys on this phone itself

        /**
         * After an update HyperOS leaves this service switched on but not running. With WRITE_SECURE_SETTINGS (granted
         * once over adb: pm grant com.mau.remote android.permission.WRITE_SECURE_SETTINGS) we take it off the list and,
         * a moment later, put it back, which starts it again (both at once read as no change). Only if it was on.
         */
        fun restore(c: android.content.Context) { // blocks about a second: call it off the main thread
            if (running != null || c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val me = android.content.ComponentName(c, Receiver::class.java)
            val cr = c.contentResolver
            fun list() = android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotEmpty() }
            // the setting may hold the short form (com.mau.remote/.Receiver): compare components, not strings
            fun others() = list().filter { android.content.ComponentName.unflattenFromString(it) != me }
            if (others().size == list().size) return // switched off by hand: leave it off
            runCatching { android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others().joinToString(":")) }
            // blocking on purpose: a delayed post could die with the process (it did on the tablet) and leave it switched off
            Thread.sleep(800)
            runCatching { android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (others() + me.flattenToShortString()).joinToString(":")) }
            Log.i("JointRemote", "restore: accessibility service switched off and on again")
        }
    }
}
