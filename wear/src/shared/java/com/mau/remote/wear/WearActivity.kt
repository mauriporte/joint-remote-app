package com.mau.remote.wear

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.mau.remote.wear.Phone.devices
import org.json.JSONArray

/** What both watch screens share: the black page, the phone's answers, and the round thin-line look. */
abstract class WatchScreen : Activity() {
    protected lateinit var page: LinearLayout
    private var listening: Any? = null
    private fun fromPhone(path: String, data: ByteArray) = when (path) {
        Phone.DEVICES -> { devices = String(data); onDevices() }
        Phone.ERROR -> toast(String(data))
        Phone.ACCENT -> getSharedPreferences("watch", MODE_PRIVATE).edit().putString("accent", String(data)).apply()
        else -> Unit
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(24), dp(28), dp(24), dp(40)) }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); isFillViewport = true; addView(page) })
    }

    override fun onResume() { super.onResume(); listening = Link.listen(this, ::fromPhone) }
    override fun onPause() { listening?.let { Link.unlisten(this, it) }; listening = null; super.onPause() }

    protected open fun onDevices() = Unit
    protected fun noPhone() = runOnUiThread { toast("The phone isn't connected") }
    protected fun icon(kind: String) = when (kind) { "tv" -> R.drawable.ic_tv; "tablet" -> R.drawable.ic_tablet; else -> R.drawable.ic_phone }

    protected fun pill(icon: Int, text: String, onClick: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), 0, dp(14), 0)
        background = ripple(shape(SURFACE, dp(22).toFloat()))
        layoutParams = LinearLayout.LayoutParams(-1, dp(44)).apply { setMargins(0, dp(4), 0, dp(4)) }
        addView(ImageView(context).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(18), dp(18)))
        addView(label(text, 14f).apply { setPadding(dp(10), 0, 0, 0); isSingleLine = true })
        setOnClickListener { onClick() }
    }

    protected fun shape(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
    protected fun ripple(d: GradientDrawable) = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), d, null)
    protected fun label(s: String, size: Float) = TextView(this).apply { text = s; textSize = size; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
    protected fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    protected fun accent() = getSharedPreferences("watch", MODE_PRIVATE).getString("accent", null)
        ?.takeIf { Regex("#[0-9A-Fa-f]{6}").matches(it) }?.let(android.graphics.Color::parseColor) ?: ORANGE
    protected fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    companion object {
        const val SURFACE = 0xFF1C1C1E.toInt()
        const val RAISED = 0xFF2C2C2E.toInt()
        const val GREY = 0xFF8E8E93.toInt()
        const val ORANGE = 0xFFE8650A.toInt() // the A.R.T. accent until the phone sends another
    }
}

/**
 * The watch's first screen: pick the device to control (the list comes from the phone). With one already picked it
 * goes straight to its remote; swiping right on the remote comes back here. The tile's name opens this list too.
 */
class WearActivity : WatchScreen() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        showDevices()
        if (state == null && !intent.getBooleanExtra(PICK, false) && Phone.target(this) != null) startActivity(Intent(this, RemoteActivity::class.java))
    }

    override fun onResume() { super.onResume(); Phone.send(this, Phone.LIST, onNoPhone = ::noPhone) }
    override fun onDevices() = showDevices()

    private fun showDevices() {
        page.removeAllViews()
        page.addView(label("Control", 16f))
        val list = JSONArray(devices)
        if (list.length() == 0) page.addView(label("Open Joint Remote on the phone and pair your devices", 13f).apply { setTextColor(GREY) })
        for (i in 0 until list.length()) {
            val d = list.getJSONObject(i)
            val t = Target(d.getString("id"), d.getString("name"), d.getString("kind"))
            page.addView(pill(icon(t.kind), if (t.id == "self") "${t.name} (phone)" else t.name) {
                Phone.setTarget(this, t)
                refreshTile(this)
                startActivity(Intent(this, RemoteActivity::class.java))
            })
        }
    }

    companion object { const val PICK = "pick" }
}

/**
 * The remote for the picked device, on one round face with no scrolling: the D-pad and OK in the middle, and a ring
 * of smaller buttons around it, Home and Vol + above, Back and Vol − below with the keyboard between,
 * previous and next at the sides, and play/pause on top. Holding Vol − mutes. Swipe right (Wear OS's own gesture)
 * to pick another device.
 */
class RemoteActivity : WatchScreen() {
    private lateinit var typing: EditText

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (Phone.target(this) == null) return finish()
        val face = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val w = minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) / resources.displayMetrics.density
        val pad = (w * 0.56f).toInt() // the D-pad's size, in dp
        face.addView(dpad(pad), FrameLayout.LayoutParams(dp(pad), dp(pad), Gravity.CENTER))

        // the ring: clockwise from the top, each at its angle, between the D-pad and the edge of the screen
        val ring = w / 2 - 22
        fun at(deg: Int, v: View) {
            face.addView(v, FrameLayout.LayoutParams(dp(SMALL), dp(SMALL), Gravity.CENTER))
            v.translationX = resources.displayMetrics.density * ring * kotlin.math.sin(Math.toRadians(deg.toDouble())).toFloat()
            v.translationY = -resources.displayMetrics.density * ring * kotlin.math.cos(Math.toRadians(deg.toDouble())).toFloat()
        }
        typing = EditText(this).apply { // off-screen: only here to bring up the watch keyboard or voice
            isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEND; alpha = 0f
            setOnEditorActionListener { v, a, _ ->
                (a == EditorInfo.IME_ACTION_SEND).also { if (it && v.text.isNotEmpty()) { Phone.text(context, v.text.toString(), ::noPhone); v.text = "" } }
            }
        }
        face.addView(typing, FrameLayout.LayoutParams(1, 1))
        at(180, round(R.drawable.ic_keyboard, "Type") { type() })
        at(45, round(R.drawable.ic_vol_up, "Volume up") { press("volume_up") })
        at(90, round(R.drawable.ic_next, "Next") { press("next") })
        at(315, round(R.drawable.ic_home, "Home") { press("home") })
        at(0, round(R.drawable.ic_play_pause, "Play or pause") { press("play_pause") })
        at(135, round(R.drawable.ic_vol_down, "Volume down, hold to mute") { press("volume_down") }.apply {
            setOnLongClickListener { press("mute"); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); true }
        })
        at(270, round(R.drawable.ic_prev, "Previous") { press("previous") })
        at(225, round(R.drawable.ic_back, "Back") { press("back") })
        setContentView(face)
    }

    private fun type() {
        typing.requestFocus()
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(typing, 0)
    }

    private fun dpad(size: Int) = FrameLayout(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(SURFACE) }
        val arrow = size * 30 / 100
        fun arrow(icon: Int, desc: String, key: String, g: Int) =
            addView(round(icon, desc, fill = Color.TRANSPARENT) { press(key) }, FrameLayout.LayoutParams(dp(arrow), dp(arrow), g))
        arrow(R.drawable.ic_up, "Up", "up", Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        arrow(R.drawable.ic_down, "Down", "down", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        arrow(R.drawable.ic_left, "Left", "left", Gravity.START or Gravity.CENTER_VERTICAL)
        arrow(R.drawable.ic_right, "Right", "right", Gravity.END or Gravity.CENTER_VERTICAL)
        addView(TextView(context).apply {
            text = "OK"; textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; contentDescription = "OK"
            background = ripple(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(RAISED); setStroke(resources.displayMetrics.density.times(1.5f).toInt(), accent()) }) // a thin ring in the A.R.T. accent (from the phone)
            setOnClickListener { press("center") }
        }, FrameLayout.LayoutParams(dp(size * 38 / 100), dp(size * 38 / 100), Gravity.CENTER))
    }

    private fun press(key: String) = Phone.key(this, key, ::noPhone)

    private fun round(icon: Int, desc: String, fill: Int = SURFACE, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon); contentDescription = desc; scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(8), dp(8), dp(8), dp(8))
        background = ripple(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) })
        setOnClickListener { onClick() }
    }

    companion object { private const val SMALL = 34 } // the ring's buttons, in dp
}
