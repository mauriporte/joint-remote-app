package com.mau.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A companion found on the network (not necessarily paired yet). */
data class Found(val id: String, val name: String, val kind: String, val host: String)

/** Talks to other devices' [Receiver]s. Blocking: call it off the main thread. */
object Client {
    private fun post(host: String, path: String, body: String, headers: Map<String, String> = emptyMap()): JSONObject {
        if (host.isEmpty()) error("its address isn't known yet: open Joint Remote here while it's on the Wi-Fi")
        val c = URL("http://$host:${Receiver.PORT}$path").openConnection() as HttpURLConnection
        c.connectTimeout = 3000; c.readTimeout = 8000; c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Connection", "close") // no reused socket, so Android's HTTP stack never silently resends a command
        headers.forEach(c::setRequestProperty)
        c.outputStream.use { it.write(body.toByteArray()) }
        val ok = c.responseCode in 200..299
        val j = JSONObject((if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty().ifEmpty { "{}" })
        if (!ok) error(j.optString("error", "HTTP ${c.responseCode}"))
        return j
    }

    /** Asks the device to show a pairing code. */
    fun pairStart(f: Found) { post(f.host, "/pair/start", "{}") }

    /** Sends the code the user read on the other screen; on success both devices remember each other. */
    fun pairFinish(c: Context, f: Found, code: String): Peer {
        val mine = JSONObject().put("id", Me.id(c)).put("name", Me.name(c)).put("kind", Me.kind(c)).put("code", code.trim())
        val j = post(f.host, "/pair/finish", mine.toString())
        return Peer(j.getString("id"), j.getString("name"), j.getString("kind"), Auth.unb64(j.getString("secret")), f.host).also { Me.save(c, it) }
    }

    fun send(c: Context, p: Peer, cmd: JSONObject): JSONObject {
        val body = cmd.toString()
        val time = System.currentTimeMillis()
        val nonce = Auth.b64(Auth.random(12))
        return post(p.host, "/cmd", body, mapOf("X-Id" to Me.id(c), "X-Time" to "$time", "X-Nonce" to nonce,
            "X-Sig" to Auth.sign(p.secret, "POST", "/cmd", time, nonce, body)))
    }

    fun key(c: Context, p: Peer, key: String) = send(c, p, JSONObject().put("type", "key").put("key", key))
    fun text(c: Context, p: Peer, text: String) = send(c, p, JSONObject().put("type", "text").put("text", text))
    fun link(c: Context, p: Peer, url: String) = send(c, p, JSONObject().put("type", "link").put("url", url))
    /** projectM on a computer: [what] is next, prev or lock (lock toggles); the desktop app relays it to projectM. */
    /** What's playing there: {"state", "title", …, "projectm": {"locked", "preset"} | false} (see [NowPlaying.json]). */
    fun now(c: Context, p: Peer) = send(c, p, JSONObject().put("type", "now"))
    /** Opens an app there: [app] is flux_music or projectm (both single-instance, so twice is harmless). */
    fun launch(c: Context, p: Peer, app: String) = send(c, p, JSONObject().put("type", "launch").put("app", app))
    fun vis(c: Context, p: Peer, what: String) = send(c, p, JSONObject().put("type", "vis").put("vis", what))
}

/**
 * Finds companions on the network (mDNS). Updates paired devices' addresses as it goes, since the router may hand
 * out new ones. Call [stop] when the screen goes away.
 */
class Discovery(private val c: Context, private val onFound: (Found) -> Unit) {
    private val nsd = c.getSystemService(NsdManager::class.java)
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(s: NsdServiceInfo) = synchronized(queue) { android.util.Log.i("JointRemote", "found ${s.serviceName}"); queue += s; next() }
        override fun onServiceLost(s: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(t: String) = Unit
        override fun onDiscoveryStopped(t: String) = Unit
        override fun onStartDiscoveryFailed(t: String, e: Int) = Unit
        override fun onStopDiscoveryFailed(t: String, e: Int) = Unit
    }

    fun start() = nsd.discoverServices(Receiver.SERVICE, NsdManager.PROTOCOL_DNS_SD, listener)
    fun stop() = runCatching { nsd.stopServiceDiscovery(listener) }

    // shortcut: resolveService handles one at a time (deprecated on 34+ but still works); fine for a handful of devices
    @Suppress("DEPRECATION")
    private fun next() {
        if (resolving) return
        val s = queue.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(s, object : NsdManager.ResolveListener {
            override fun onResolveFailed(s: NsdServiceInfo, e: Int) { android.util.Log.w("JointRemote", "resolving ${s.serviceName} failed: $e"); done() }
            override fun onServiceResolved(s: NsdServiceInfo) {
                val id = s.attributes["id"]?.decodeToString()
                android.util.Log.i("JointRemote", "resolved ${s.serviceName} id=$id addresses=${if (android.os.Build.VERSION.SDK_INT >= 34) s.hostAddresses else s.host}")
                // Android 14+ may put an IPv6 address first in .host, which made the tablet and a Linux desktop look "not seen":
                // look through all of them
                val addresses = if (android.os.Build.VERSION.SDK_INT >= 34) s.hostAddresses else listOfNotNull(s.host)
                // IPv4 if announced; else the IPv6 one in URL form, scope included (a Linux desktop reached a phone with only
                // fe80::…%wlan0)
                val host = addresses.filterIsInstance<java.net.Inet4Address>().firstOrNull()?.hostAddress
                    ?: addresses.filterIsInstance<java.net.Inet6Address>().firstOrNull()?.hostAddress?.let { "[$it]" }
                if (id != null && host != null && id != Me.id(c)) {
                    Me.peer(c, id)?.takeIf { it.host != host }?.let { Me.save(c, it.copy(host = host)) }
                    onFound(Found(id, s.serviceName, s.attributes["kind"]?.decodeToString().orEmpty(), host))
                }
                done()
            }
        })
    }

    private fun done() = synchronized(queue) { resolving = false; next() }
}
