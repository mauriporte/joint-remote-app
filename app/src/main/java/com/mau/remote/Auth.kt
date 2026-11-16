package com.mau.remote

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.provider.Settings
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Requests between companions are signed with the secret two devices agreed on when they paired:
 * HMAC-SHA256 over method, path, time, a one-off nonce and the body. The receiver refuses stale times and repeated
 * nonces, so a request seen on the network can't be sent again.
 * shortcut: no TLS, so links and text cross the LAN readable; upgrade to pinned TLS if that ever matters.
 */
object Auth {
    const val SKEW_MS = 30_000L
    private val rnd = SecureRandom()

    fun random(bytes: Int) = ByteArray(bytes).also(rnd::nextBytes)
    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)

    fun sign(secret: ByteArray, method: String, path: String, time: Long, nonce: String, body: String): String =
        b64(Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(secret, "HmacSHA256")); doFinal("$method\n$path\n$time\n$nonce\n$body".toByteArray()) })

    /** Remembers recent nonces for the receiver. */
    class Verifier {
        private val seen = LinkedHashMap<String, Long>()

        @Synchronized
        fun ok(secret: ByteArray, method: String, path: String, time: Long, nonce: String, body: String, sig: String, now: Long): Boolean {
            if (kotlin.math.abs(now - time) > SKEW_MS || nonce.length !in 8..64) return false
            seen.entries.removeAll { now - it.value > 2 * SKEW_MS }
            if (nonce in seen) return false
            if (!MessageDigest.isEqual(sign(secret, method, path, time, nonce, body).toByteArray(), sig.toByteArray())) return false
            seen[nonce] = now
            return true
        }
    }
}

/** A paired device: what we need to talk to it, and to check what it sends us. */
data class Peer(val id: String, val name: String, val kind: String, val secret: ByteArray, val host: String) {
    fun json() = JSONObject().put("name", name).put("kind", kind).put("secret", Auth.b64(secret)).put("host", host).toString()
}

/** This device's identity and its paired devices, in app-private storage. */
object Me {
    private fun prefs(c: Context) = c.getSharedPreferences("me", Context.MODE_PRIVATE)
    private fun store(c: Context) = c.getSharedPreferences("peers", Context.MODE_PRIVATE)

    fun id(c: Context): String = prefs(c).getString("id", null)
        ?: Auth.b64(Auth.random(9)).replace('/', '_').replace('+', '-').also { prefs(c).edit().putString("id", it).apply() }

    fun name(c: Context): String = Settings.Global.getString(c.contentResolver, "device_name") ?: Build.MODEL

    fun kind(c: Context) = when {
        c.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION -> "tv"
        c.resources.configuration.smallestScreenWidthDp >= 600 -> "tablet"
        else -> "phone"
    }

    fun peer(c: Context, id: String): Peer? = store(c).getString(id, null)?.let {
        val j = JSONObject(it)
        Peer(id, j.getString("name"), j.optString("kind"), Auth.unb64(j.getString("secret")), j.optString("host"))
    }
    /** The devices to list. [peer] still finds the hidden ones, so their signed commands keep working. */
    fun peers(c: Context): List<Peer> = store(c).all.keys.mapNotNull { peer(c, it) }.filter { it.host !in hidden }
        .sortedWith(compareBy({ order(c).indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }, { it.name })) // the user's order, new ones last by name
    private fun order(c: Context) = prefs(c).getString("order", "").orEmpty().split(',').filter { it.isNotEmpty() }

    /** Puts [id] where [to] is: after it when moving down the list, before it when moving up. */
    fun move(c: Context, id: String, to: String) =
        prefs(c).edit().putString("order", moved(peers(c).map { it.id }, id, to).joinToString(",")).apply()

    fun moved(ids: List<String>, id: String, to: String): List<String> {
        val from = ids.indexOf(id); val at = ids.indexOf(to)
        if (from < 0 || at < 0 || from == at) return ids
        // after removal, index [at] is just past [to] when moving down, and [to]'s own place when moving up
        return ids.toMutableList().apply { removeAt(from); add(at, id) }
    }
    private val hidden = BuildConfig.HIDDEN_HOSTS.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    fun save(c: Context, p: Peer) = store(c).edit().putString(p.id, p.json()).apply()
    fun forget(c: Context, id: String) = store(c).edit().remove(id).apply()
}
