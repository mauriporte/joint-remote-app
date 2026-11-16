package com.mau.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Color

/**
 * The A.R.T. accent (the OK ring). Joint Remote has no settings and no HA token, so Joint Launcher on the same device
 * hands it the accent it paints with (its own override, else the shared one from the master overlay):
 * an explicit broadcast com.mau.remote.ACCENT with "accent" = "#RRGGBB", or empty for the default orange.
 */
object Accent {
    const val ORANGE = 0xFFE8650A.toInt() // the A.R.T. accent until someone picks another
    private fun prefs(c: Context) = c.getSharedPreferences("me", Context.MODE_PRIVATE)

    fun parse(hex: String?): Int? = hex?.trim()?.takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) }?.let(Color::parseColor)
    fun hex(c: Context) = prefs(c).getString("accent", null)?.takeIf { parse(it) != null }
    fun color(c: Context) = parse(hex(c)) ?: ORANGE

    class Receiver : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val v = parse(i.getStringExtra("accent"))?.let { String.format("#%06X", it and 0xFFFFFF) }
            if (v == hex(c)) return
            prefs(c).edit().putString("accent", v).apply()
            RemoteWidget.redrawAll(c)
            WatchRelay.sendAccent(c)
        }
    }
}
