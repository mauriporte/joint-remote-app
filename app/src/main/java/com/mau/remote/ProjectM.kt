package com.mau.remote

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * The local projectM visualizer, on UDP 127.0.0.1:47778 (art-flux-music): bare words in, and "status" answers one JSON
 * line {"projectm":true,"locked":…,"group":…,"preset":…}. Nothing answers on a device without projectM.
 */
object ProjectM {
    val WORDS = setOf("next", "prev", "lock", "lock on", "lock off", "follow", "follow on", "follow off")
    private const val PORT = 47778
    // IPv4 on purpose: Android's getLoopbackAddress() is ::1, and projectM listens on 127.0.0.1 only
    private val HOST: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    fun send(word: String) = DatagramSocket().use { val b = word.toByteArray(); it.send(DatagramPacket(b, b.size, HOST, PORT)) }

    /** {"locked", "follow", "preset"} when projectM answers within ~300 ms, else null (not running here). */
    fun status(): JSONObject? = runCatching {
        DatagramSocket().use { s ->
            s.soTimeout = 300
            val b = "status".toByteArray(); s.send(DatagramPacket(b, b.size, HOST, PORT))
            val buf = ByteArray(4096); val p = DatagramPacket(buf, buf.size); s.receive(p)
            val j = JSONObject(String(p.data, 0, p.length))
            if (!j.optBoolean("projectm")) null
            else JSONObject().put("locked", j.optBoolean("locked")).put("follow", j.optBoolean("follow")).put("preset", j.optString("preset").ifEmpty { null } ?: JSONObject.NULL)
        }
    }.getOrNull()

    /**
     * projectM's remembered follow setting, also when projectM isn't open: an ordered broadcast
     * com.mau.flux.pm.FOLLOW with "follow" = get | on | off | toggle to its package; the result is "1" or "0".
     * Null when no projectM app answers within half a second.
     */
    fun followSetting(c: Context, what: String = "get"): Boolean? {
        for (pkg in Apps.installedPackages(c, "projectm")) ask(c, pkg, "com.mau.flux.pm.FollowReceiver", "com.mau.flux.pm.FOLLOW", "follow", what)?.let { return it == "1" }
        return null
    }

    /** An ordered broadcast to projectM's exported receiver; its result data, or null when nothing answers within half a second. */
    internal fun ask(c: Context, pkg: String, receiver: String, action: String, key: String, value: String, waitMs: Long = 500): String? {
        val done = CountDownLatch(1); var result: String? = null
        // by explicit component (HyperOS drops package-only broadcasts), and to a never-opened ("stopped") projectM too
        val i = Intent(action).setComponent(android.content.ComponentName(pkg, receiver))
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES).putExtra(key, value)
        c.sendOrderedBroadcast(i, null,
            object : BroadcastReceiver() { override fun onReceive(x: Context, i: Intent) { result = resultData; done.countDown() } },
            handler, Activity.RESULT_OK, null, null)
        return if (done.await(waitMs, TimeUnit.MILLISECONDS)) result else null
    }
    private val handler by lazy { Handler(HandlerThread("ProjectMFollow").apply { start() }.looper) }

    /** A vis word from a remote: straight to the open projectM; a follow change also when projectM is closed (the remembered setting). */
    fun vis(c: Context, word: String) {
        if (word.startsWith("follow") && status() == null) followSetting(c, word.removePrefix("follow").trim().ifEmpty { "toggle" })
        else send(word)
    }

    /** What "now" adds about projectM and the launchable apps: projectm {locked, follow, preset} | false, projectmFollow, apps. */
    fun nowFields(c: Context, j: JSONObject): JSONObject {
        val st = status()
        return j.put("projectm", st ?: false).put("projectmFollow", st?.optBoolean("follow") ?: followSetting(c) ?: JSONObject.NULL)
            .put("apps", Apps.installed(c))
    }
}
