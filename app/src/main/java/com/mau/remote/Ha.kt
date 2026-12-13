package com.mau.remote

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.security.MessageDigest

/**
 * Home Assistant's art_player integration drives this device on the Receiver's port, under /ha/ (PTT plan, section 6):
 * a Bearer token per device, made here and shown in Settings, good only for /ha/… (never /cmd: it can play sound and
 * read this state, plus the ring's few keys in KEYS, nothing else). Also this device's reaction setting, which HA mirrors as a switch.
 *   POST /ha/key {key}  (one of KEYS, through the accessibility service)
 *   POST /ha/play {url}  /ha/clip {id, lang?}  /ha/stop  /ha/volume {level 0–1}  /ha/reaction {on}  /ha/react {state}
 *   GET  /ha/state → {playing, volume, reaction, url?, clips_version?}   /ha/clips → {version, ids}
 * The optional header X-HA-Base (http://<ha>:8123) tells us where HA is, for the clips.
 */
object Ha {
    private fun prefs(c: Context) = c.getSharedPreferences("ha", Context.MODE_PRIVATE)

    fun token(c: Context): String = prefs(c).getString("token", null)
        ?: Auth.b64(Auth.random(24)).replace('+', '-').replace('/', '_').also { prefs(c).edit().putString("token", it).apply() }

    fun base(c: Context): String? = prefs(c).getString("base", null)

    /**
     * Until HA pairs or calls with X-HA-Base, find it the way the HA apps do: its zeroconf announcement
     * (_home-assistant._tcp, TXT internal_url), so the stored clips and reaction videos arrive on their own
     * (the owner: "stored on the devices themselves"). A paired or calling HA's address always wins over this.
     */
    @Volatile private var finding = false
    fun discover(c: Context) {
        if (base(c) != null || finding) return
        finding = true
        val app = c.applicationContext
        val nsd = app.getSystemService(android.net.nsd.NsdManager::class.java)
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        lateinit var listener: android.net.nsd.NsdManager.DiscoveryListener
        listener = object : android.net.nsd.NsdManager.DiscoveryListener {
            override fun onServiceFound(s: android.net.nsd.NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(s, object : android.net.nsd.NsdManager.ResolveListener {
                    override fun onResolveFailed(i: android.net.nsd.NsdServiceInfo, e: Int) = Unit
                    override fun onServiceResolved(i: android.net.nsd.NsdServiceInfo) {
                        val url = discovered(i.attributes["internal_url"]?.toString(Charsets.UTF_8),
                            (i.host as? java.net.Inet4Address)?.hostAddress, i.port) ?: return
                        if (base(app) == null) {
                            prefs(app).edit().putString("base", url).apply()
                            android.util.Log.i("JointRemote", "Home Assistant found on the network: $url")
                            Clips.refresh(app, force = true)
                        }
                        if (stop.compareAndSet(false, true)) runCatching { nsd.stopServiceDiscovery(listener) }
                    }
                })
            }
            override fun onServiceLost(s: android.net.nsd.NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(t: String) = Unit
            override fun onDiscoveryStopped(t: String) { finding = false }
            override fun onStartDiscoveryFailed(t: String, e: Int) { finding = false }
            override fun onStopDiscoveryFailed(t: String, e: Int) { finding = false }
        }
        runCatching { nsd.discoverServices("_home-assistant._tcp", android.net.nsd.NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { finding = false }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (stop.compareAndSet(false, true)) runCatching { nsd.stopServiceDiscovery(listener) } }, 30_000)
    }

    /** http://<HA's announced IPv4>:<port> (Android can't always resolve .local names), else its announced internal_url. */
    internal fun discovered(internalUrl: String?, host: String?, port: Int): String? =
        host?.let { "http://$it:${if (port > 0) port else 8123}" }
            ?: internalUrl?.trim()?.trimEnd('/')?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    fun reaction(c: Context): Boolean = prefs(c).getBoolean("reaction", true) // on for new devices
    fun setReaction(c: Context, on: Boolean) { prefs(c).edit().putBoolean("reaction", on).apply(); if (!on) Receiver.running?.reaction?.show("off") }

    /** What the overlay shows (see Reaction): HA's /ha/react, the launchers' "reaction" call, and every answer while it plays. */
    @Volatile var reactionState = "off"; private set
    val STATES = setOf("thinking", "answering", "off")
    /** The Bluetooth ring's keys: navigation, volume and play/pause only; no Home, text, links or apps. */
    val KEYS = setOf("up", "down", "left", "right", "center", "back", "volume_up", "volume_down", "play_pause")
    fun react(state: String) { require(state in STATES) { "unknown reaction $state" }; reactionState = state; Receiver.running?.reaction?.show(state) }

    /** Constant-time "Bearer <token>" check. */
    fun authorized(header: String?, token: String): Boolean =
        header != null && header.startsWith("Bearer ") && MessageDigest.isEqual(header.removePrefix("Bearer ").trim().toByteArray(), token.toByteArray())

    /** Device language for clips: Spanish if the device is, else English. */
    fun lang(): String = if (java.util.Locale.getDefault().language == "es") "es" else "en"

    /** /ha/pair hands out the token once, after the owner taps Allow on this device; re-armed from Settings. Fresh devices start armed. */
    fun armed(c: Context): Boolean = prefs(c).getBoolean("armed", true)
    fun setArmed(c: Context, on: Boolean) = prefs(c).edit().putBoolean("armed", on).apply()
    private val asking = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun learnBase(c: Context, headers: Map<String, String>) =
        headers["x-ha-base"]?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { b ->
            if (b != base(c)) { prefs(c).edit().putString("base", b).apply(); Clips.refresh(c, force = true) }
        }

    /** No token: blocks up to 60 s on an Allow / Deny prompt on this screen. The token leaves the device only in an allowed answer. */
    @Volatile private var lastPair = 0L

    /** Request {name?, ha_base?, nonce? (32 hex, echoed), code? (4 digits, shown)} → 200 {token, nonce, id, name} | 403 denied | 408 timeout | 409 busy / not armed | 429. */
    internal fun pairCheck(j: JSONObject): String? = when {
        j.has("nonce") && !Regex("[0-9a-fA-F]{32}").matches(j.optString("nonce")) -> "nonce must be 32 hex"
        j.has("code") && !Regex("[0-9]{4}").matches(j.optString("code")) -> "code must be 4 digits"
        else -> null
    }

    private fun pair(c: Context, headers: Map<String, String>, body: String, from: InetAddress?): Pair<Int, JSONObject> {
        if (from == null || !(from.isSiteLocalAddress || from.isLoopbackAddress || from.isLinkLocalAddress)) return 403 to err("LAN only")
        val j = runCatching { JSONObject(body) }.getOrElse { return 400 to err("bad JSON") }
        pairCheck(j)?.let { return 400 to err(it) }
        if (!armed(c)) return 409 to err("not armed: tap Pair again in Joint Remote")
        val r = Receiver.running ?: return 503 to err("receiver not running")
        val now = System.currentTimeMillis()
        if (now - lastPair < 10_000) return 429 to err("one pairing every 10 s")
        if (!asking.compareAndSet(false, true)) return 409 to err("busy")
        lastPair = now
        try {
            val who = j.optString("name").ifBlank { "Home Assistant" }.take(40)
            val es = lang() == "es"
            val code = j.optString("code").takeIf { it.isNotEmpty() }?.let { (if (es) "\nCódigo " else "\nCode ") + it }.orEmpty()
            val answer = r.confirm(if (es) "¿Permitir que $who controle este dispositivo?$code" else "Allow $who to control this device?$code",
                if (es) "Permitir" else "Allow", if (es) "Denegar" else "Deny", 60_000)
                ?: return 408 to err("timeout")
            if (!answer) return 403 to err("denied")
            setArmed(c, false)
            learnBase(c, headers + listOfNotNull(j.optString("ha_base").takeIf { it.isNotBlank() }?.let { "x-ha-base" to it }))
            android.util.Log.i("JointRemote", "Home Assistant paired ($who)")
            return 200 to JSONObject().put("token", token(c)).apply { j.optString("nonce").takeIf { it.isNotEmpty() }?.let { put("nonce", it) } }.put("id", Me.id(c)).put("name", Me.name(c))
        } finally { asking.set(false) }
    }

    fun handle(c: Context, method: String, path: String, headers: Map<String, String>, body: String, from: InetAddress? = null): Pair<Int, JSONObject> {
        if ("$method $path" == "POST /ha/pair") return pair(c, headers, body, from)
        if (!authorized(headers["authorization"], token(c))) return 401 to JSONObject().put("error", "unauthorized").put("pair", true)
        if (method == "POST") android.util.Log.i("JointRemote", "ha: $path")
        learnBase(c, headers)
        Clips.refresh(c) // at most every 10 min: picks up a new version without HA telling us
        val j = if (body.isBlank()) JSONObject() else JSONObject(body)
        return when ("$method $path") {
            "POST /ha/play" -> {
                val url = j.getString("url")
                if (Uri.parse(url).scheme !in setOf("http", "https")) 400 to err("absolute http(s) URL only")
                else { Speaker.play(c, Uri.parse(url), "answer", null); ok() }
            }
            "POST /ha/clip" -> {
                val id = j.getString("id")
                val known = Clips.manifest(c)?.let { Clips.pick(it, id, "en") != null }
                when {
                    known == null && base(c) == null -> 503 to err("HA address unknown")
                    known == null -> 503 to err("clips not downloaded yet")
                    !known -> 404 to err("unknown clip")
                    else -> Clips.source(c, id, j.optString("lang").ifEmpty { lang() })
                        ?.let { Speaker.play(c, it, "clip", null); ok() } ?: (503 to err("clip not cached and HA address unknown"))
                }
            }
            "POST /ha/key" -> j.getString("key").let { k ->
                if (k !in KEYS) 400 to err("key must be one of ${KEYS.joinToString()}")
                else Receiver.running?.key(k) ?: (503 to err("accessibility service off"))
            }
            "POST /ha/stop" -> { Speaker.stop(c); ok() }
            "POST /ha/volume" -> { Speaker.setVolume(c, j.getDouble("level")); ok() }
            "POST /ha/reaction" -> { setReaction(c, j.getBoolean("on")); ok() }
            "POST /ha/react" -> { react(j.getString("state")); ok() }
            "GET /ha/state" -> 200 to JSONObject().put("playing", Speaker.playing).put("volume", Math.round(Speaker.volume(c) * 100) / 100.0)
                .put("reaction", reaction(c)).apply { Speaker.url?.let { put("url", it) }; Clips.manifest(c)?.let { put("clips_version", it.version) } }
            "GET /ha/clips" -> Clips.manifest(c)?.let { m -> 200 to JSONObject().put("version", m.version).put("ids", JSONArray(m.clips.keys.sorted())) }
                ?: (200 to JSONObject().put("version", JSONObject.NULL).put("ids", JSONArray()))
            else -> 404 to err("not found")
        }
    }

    private fun err(m: String) = JSONObject().put("error", m)
    private fun ok() = 200 to JSONObject().put("ok", true)
}
