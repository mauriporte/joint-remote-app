package com.mau.remote

import android.content.Context
import android.content.Intent
import org.json.JSONObject

/** The apps the launch buttons open, {"type":"launch","app":…}; each name may be any of these packages on this device. */
object Apps {
    private val PACKAGES = mapOf(
        "flux_music" to listOf("com.mau.flux.tablet.music", "com.mau.flux.phone.music", "com.mau.flux.tv.music"),
        "projectm" to listOf("com.mau.flux.tablet.projectm", "com.mau.flux.phone.projectm", "com.mau.flux.tv.projectm"),
    )

    private fun intent(c: Context, app: String): Intent? = PACKAGES[app].orEmpty().firstNotNullOfOrNull { p ->
        c.packageManager.getLaunchIntentForPackage(p) ?: c.packageManager.getLeanbackLaunchIntentForPackage(p)
    }

    /** The installed packages for [app] here (there's at most one, in practice). */
    fun installedPackages(c: Context, app: String) = PACKAGES.getValue(app).filter { p ->
        runCatching { c.packageManager.getPackageInfo(p, 0) }.isSuccess
    }

    private val OVERLAY = mapOf(
        "projectm" to ("com.mau.flux.pm.OverlayReceiver" to "com.mau.flux.pm.OVERLAY"),
        "flux_music" to ("com.mau.flux.FluxOverlayReceiver" to "com.mau.flux.OVERLAY"),
    )

    /** "1" shown, "0" hidden, "denied" (no overlay permission), or null (no answer). */
    private fun overlay(c: Context, app: String): String? = OVERLAY[app]?.let { (receiver, action) ->
        installedPackages(c, app).firstNotNullOfOrNull { ProjectM.ask(c, it, receiver, action, "overlay", "show", waitMs = 3000) } // a cold start takes > 0.5 s on the TV
    }

    /** {"flux_music": bool, "projectm": bool}: installed here. */
    fun installed(c: Context) = JSONObject().apply { PACKAGES.keys.forEach { put(it, intent(c, it) != null) } }

    /** 200 started, 400 unknown app, 404 not installed here. Started from the Receiver (a bound accessibility service may start activities). */
    fun launch(c: Context, app: String): Pair<Int, JSONObject> {
        if (app !in PACKAGES) return 400 to JSONObject().put("error", "unknown app $app")
        val i = intent(c, app) ?: return 404 to JSONObject().put("error", "not installed here")
        // something playing: as an overlay, so the player keeps going under it; the activity if overlays aren't allowed
        if (runCatching { NowPlaying.json(c).optString("state") == "playing" }.getOrDefault(false)) {
            val o = overlay(c, app)
            android.util.Log.i("JointRemote", "launch $app: something plays, overlay answered ${o ?: "nothing (timeout)"}")
            // no answer yet may still be a "1" on its way: never start the activity over a late overlay (it pauses the player)
            if (o == "1" || o == null) return 200 to JSONObject().put("ok", true).put("overlay", true)
        }
        c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return 200 to JSONObject().put("ok", true)
    }
}
