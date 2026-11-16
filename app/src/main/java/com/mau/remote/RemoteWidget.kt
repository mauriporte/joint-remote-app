package com.mau.remote

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import android.widget.Toast

/**
 * A remote on the home screen (Joint Launcher hosts two in its slide-out drawers): the app's ring look, one device per
 * widget, picked in [RemoteWidgetConfig]. A press is a broadcast back here; we tick the vibrator and send the key
 * the same way the app does (Google's remote protocol for the TV, the Receiver for the others).
 */
class RemoteWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = ids.forEach { draw(c, m, it) }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) = draw(c, m, id)
    override fun onDeleted(c: Context, ids: IntArray) = ids.forEach { prefs(c).edit().remove("$it").apply() }

    /** A widget button press. Not exported: only our own PendingIntents reach it, never another app's broadcast. */
    class Press : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
        val p = target(c, i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0)) ?: return
        val key = i.getStringExtra(KEY) ?: return
        c.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE))
        val done = goAsync() // the network takes a moment; Android keeps us alive until finish()
        Thread {
            runCatching { Control.key(c, p, key) }.onFailure { e ->
                val msg = if (!Atv.paired(c, p.host) && p.kind == "tv") "Open Joint Remote and press a key on ${p.name} once to pair its remote" else "${p.name}: ${e.message}"
                Handler(Looper.getMainLooper()).post { Toast.makeText(c, msg, Toast.LENGTH_LONG).show() }
            }
            done.finish()
        }.start()
        }
    }

    companion object {
        private const val PRESS = "com.mau.remote.WIDGET_PRESS"
        private const val KEY = "key"
        const val DEVICE = "com.mau.remote.DEVICE" // the device's name, in the widget's options, for Joint Launcher

        // the grid's buttons and the keys they press (RemoteViews has no long-press, so no mute here)
        private val KEYS = mapOf(
            R.id.w_up to "up", R.id.w_down to "down", R.id.w_left to "left", R.id.w_right to "right", R.id.w_ok to "center",
            R.id.w_play_pause to "play_pause", R.id.w_vol_up to "volume_up", R.id.w_next to "next", R.id.w_vol_down to "volume_down",
            R.id.w_back to "back", R.id.w_prev to "previous", R.id.w_home to "home",
        )

        private fun prefs(c: Context) = c.getSharedPreferences("widgets", Context.MODE_PRIVATE)
        fun target(c: Context, id: Int) = prefs(c).getString("$id", null)?.let { Me.peer(c, it) }
        fun setTarget(c: Context, id: Int, peer: String) = prefs(c).edit().putString("$id", peer).apply()

        fun draw(c: Context, m: AppWidgetManager, id: Int) {
            val p = target(c, id)
            val v = RemoteViews(c.packageName, R.layout.remote_widget)
            v.setTextViewText(R.id.w_name, p?.name ?: "Tap to pick a device")
            v.setInt(R.id.w_ring, "setColorFilter", Accent.color(c))
            // the name in the corner (or OK, before a device is picked) opens the picker, to change the device any time
            val pick = PendingIntent.getActivity(c, id, Intent(c, RemoteWidgetConfig::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.w_name, pick)
            if (p == null) v.setOnClickPendingIntent(R.id.w_ok, pick)
            else {
                KEYS.forEach { (view, key) ->
                    // a distinct data URI per widget and key, or Android would hand every button the same PendingIntent
                    val i = Intent(c, Press::class.java).setAction(PRESS).setData(android.net.Uri.parse("jointremote://widget/$id/$key"))
                        .putExtra(KEY, key).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    v.setOnClickPendingIntent(view, PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                }
                v.setOnClickPendingIntent(R.id.w_keyboard, PendingIntent.getActivity(c, id, Intent(c, TypeActivity::class.java)
                    .putExtra(TypeActivity.PEER, p.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            // a square in the middle of whatever box the launcher gives us, so the ring stays round
            if (Build.VERSION.SDK_INT >= 31) {
                val o = m.getAppWidgetOptions(id)
                val portrait = c.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                val w = o.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH)
                val h = o.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
                val s = minOf(w, h).toFloat()
                if (s > 0) {
                    v.setViewLayoutWidth(R.id.w_square, s, TypedValue.COMPLEX_UNIT_DIP)
                    v.setViewLayoutHeight(R.id.w_square, s, TypedValue.COMPLEX_UNIT_DIP)
                }
            }
            m.updateAppWidget(id, v)
            // tell the launcher which device this remote controls (its buttons and card titles show the name); only on a
            // change, since updating options calls onAppWidgetOptionsChanged, which draws again
            if (m.getAppWidgetOptions(id).getString(DEVICE) != p?.name) m.updateAppWidgetOptions(id, Bundle().apply { putString(DEVICE, p?.name) })
        }

        /** Redraws every remote widget (after pairing or forgetting a device). */
        fun redrawAll(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            m.getAppWidgetIds(ComponentName(c, RemoteWidget::class.java)).forEach { draw(c, m, it) }
        }
    }
}

/** Picks the device a remote widget controls: shown when it's placed, and when an unset one is tapped. */
class RemoteWidgetConfig : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad); setBackgroundColor(Color.BLACK) }
        list.addView(TextView(this).apply { text = "Which device does this remote control?"; textSize = 18f; setTextColor(Color.WHITE); setPadding(0, 0, 0, pad) })
        val peers = Me.peers(this)
        if (peers.isEmpty()) list.addView(TextView(this).apply { text = "Pair a device in Joint Remote first."; setTextColor(Color.LTGRAY) })
        peers.forEach { p ->
            list.addView(Button(this).apply {
                text = p.name; isAllCaps = false
                setOnClickListener {
                    RemoteWidget.setTarget(this@RemoteWidgetConfig, id, p.id)
                    RemoteWidget.draw(this@RemoteWidgetConfig, AppWidgetManager.getInstance(this@RemoteWidgetConfig), id)
                    setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                    finish()
                }
            })
        }
        setContentView(list)
    }
}

/** The widget's keyboard: type, then it's sent in one go into the focused field on the device. */
class TypeActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val p = Me.peer(this, intent.getStringExtra(PEER).orEmpty()) ?: return finish()
        setTitle("Type for ${p.name}")
        val text = EditText(this).apply { hint = "Sent to the focused field"; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEND; gravity = Gravity.CENTER }
        text.setOnEditorActionListener { _, a, _ ->
            (a == EditorInfo.IME_ACTION_SEND).also {
                if (it && text.text.isNotEmpty()) {
                    val t = text.text.toString()
                    Thread { runCatching { Client.text(applicationContext, p, t) }.onFailure { e ->
                        Handler(Looper.getMainLooper()).post { Toast.makeText(applicationContext, "${p.name}: ${e.message}", Toast.LENGTH_LONG).show() }
                    } }.start()
                    finish()
                }
            }
        }
        setContentView(text)
        text.requestFocus()
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }

    companion object { const val PEER = "peer" }
}
