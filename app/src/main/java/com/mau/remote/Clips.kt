package com.mau.remote

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * The stored recordings (greetings, fixed short replies) and the reaction videos, from HA's versioned list at
 * <HA>/local/jarvis/clips/manifest.json: {"version":N,"clips":{id:{es,en}},"reactions":{who:{state:path}}}, paths
 * relative to HA. Downloaded once into Joint Remote's own files and again only when the version changes; HA's address
 * comes from the X-HA-Base header of its own calls (see Ha), so no address is ever typed or committed.
 */
object Clips {
    const val MANIFEST = "/local/jarvis/clips/manifest.json"
    private const val RECHECK_MS = 10 * 60_000L
    @Volatile private var lastCheck = 0L
    @Volatile private var busy = false

    class Manifest(val version: String, val clips: Map<String, Map<String, String>>, val reactions: Map<String, Map<String, String>>,
                   val alpha: Map<String, Map<String, String>> = emptyMap())

    fun parse(s: String): Manifest {
        val j = JSONObject(s)
        fun table(k: String) = j.optJSONObject(k)?.let { t -> t.keys().asSequence().associateWith { id ->
            t.getJSONObject(id).let { e -> e.keys().asSequence().associateWith { e.getString(it) } } } }.orEmpty()
        return Manifest(j.get("version").toString(), table("clips"), table("reactions"), table("reactions_alpha"))
    }

    /** The path for [id] in [lang], else in the other language; null for an unknown id. */
    fun pick(m: Manifest, id: String, lang: String): Pair<String, String>? {
        val e = m.clips[id] ?: return null
        val l = if (lang in e) lang else e.keys.firstOrNull() ?: return null
        return l to e.getValue(l)
    }

    /** Relative paths ("/local/…", "greetings/x.flac") resolve against the manifest's own address. */
    fun resolve(base: String, path: String): String = URL(URL(base.trimEnd('/') + MANIFEST), path).toString()

    private fun dir(c: Context) = File(c.filesDir, "clips").apply { mkdirs() }
    private fun file(c: Context, id: String, lang: String, path: String) =
        File(dir(c), "${id}_$lang.${path.substringAfterLast('.', "bin").take(5)}".replace(Regex("[^A-Za-z0-9_.-]"), "_"))

    fun manifest(c: Context): Manifest? = File(dir(c), "manifest.json").takeIf { it.exists() }?.let { runCatching { parse(it.readText()) }.getOrNull() }

    /** What to play for [id]: the cached file, else HA's copy (streamed). Null: unknown id or HA's address not known yet. */
    fun source(c: Context, id: String, lang: String): android.net.Uri? {
        val m = manifest(c) ?: return null
        val (l, path) = pick(m, id, lang) ?: return null
        val f = file(c, id, l, path)
        if (f.exists()) return android.net.Uri.fromFile(f)
        return Ha.base(c)?.let { android.net.Uri.parse(resolve(it, path)) }
    }

    /** The cached reaction video for [who] ("luna", "jarvis") and [key] ("pensando", "working", "greeting"), if downloaded. */
    fun reactionFile(c: Context, who: String, key: String): File? {
        val path = manifest(c)?.reactions?.get(who)?.get(key) ?: return null
        return file(c, "reaction_$who", key, path).takeIf { it.exists() }
    }

    /** The transparent version (animated WebP with alpha, manifest "reactions_alpha"), if HA lists one and it's downloaded. */
    fun alphaFile(c: Context, who: String, key: String): File? {
        val path = manifest(c)?.alpha?.get(who)?.get(key) ?: return null
        return file(c, "alpha_$who", key, path).takeIf { it.exists() }
    }

    /** Re-reads HA's list at most every 10 min (or now, [force]), in the background; downloads what's new when the version changed. */
    fun refresh(c: Context, force: Boolean = false) {
        val base = Ha.base(c) ?: return
        val now = System.currentTimeMillis()
        if (busy || (!force && now - lastCheck < RECHECK_MS)) return
        busy = true; lastCheck = now
        val app = c.applicationContext
        Thread {
            runCatching {
                val text = get(base.trimEnd('/') + MANIFEST).toString(Charsets.UTF_8)
                val m = parse(text)
                if (m.version == manifest(app)?.version) return@runCatching
                for ((id, langs) in m.clips) for ((l, path) in langs) file(app, id, l, path).writeBytes(get(resolve(base, path)))
                for ((who, states) in m.reactions) for ((st, path) in states) file(app, "reaction_$who", st, path).writeBytes(get(resolve(base, path)))
                for ((who, states) in m.alpha) for ((st, path) in states) file(app, "alpha_$who", st, path).writeBytes(get(resolve(base, path)))
                File(dir(app), "manifest.json").writeText(text) // last: a broken download leaves the old version to retry
                Log.i("JointRemote", "clips: version ${m.version}, ${m.clips.size} clips, ${m.reactions.size} reaction sets")
            }.onFailure { Log.w("JointRemote", "clips: refresh failed", it) }
            busy = false
        }.start()
    }

    private fun get(url: String): ByteArray = (URL(url).openConnection() as HttpURLConnection).run {
        connectTimeout = 5000; readTimeout = 15000
        try { if (responseCode != 200) error("HTTP $responseCode for $url"); inputStream.use { it.readBytes() } } finally { disconnect() }
    }
}
