package com.mau.remote

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * The remote, styled like Google's TV remote app: black, round buttons, thin line icons. Every paired device has its
 * own remote that folds open and shut, so two devices can be controlled side by side. Also the share target for links
 * ("Share > Joint Remote" sends it to a device, where it lands copied) and the way to send files with Blip.
 */
class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor() // one at a time, so key presses arrive in order
    private val open = HashSet<String>() // devices whose remote is unfolded
    private var sharedLink: String? = null // set when opened from the share sheet: the next device tapped gets it
    private var filesFor: Peer? = null
    private lateinit var devices: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        sharedLink = intent.takeIf { it.action == Intent.ACTION_SEND }?.getStringExtra(Intent.EXTRA_TEXT)?.let(::linkIn)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 0) // for links that arrive here

        val root = column().apply { setPadding(dp(16), dp(20), dp(16), dp(24)) }
        // the title, centred, with the app's icon
        root.addView(LinearLayout(this).apply { // turned: the icon under the title, which keeps the title's strip between the remotes narrow
            gravity = Gravity.CENTER; orientation = if (landscape()) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            val icon = ImageView(context).apply { setImageResource(R.drawable.icon) }
            if (sharedLink == null && !landscape()) addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) })
            addView(label(if (sharedLink != null) "Send this link to…" else "Joint Remote", 24f).apply { isSingleLine = true }, LinearLayout.LayoutParams(-2, -2))
            if (sharedLink == null && landscape()) addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { topMargin = dp(6) })
        }, LinearLayout.LayoutParams(-1, -2))
        status = label("", 14f).apply { setTextColor(GREY); gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(12)) }.also { root += it }
        Thread { Receiver.restore(applicationContext) }.start()
        if (!receiving()) root += pill(R.drawable.ic_phone, "Let other devices control this one") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        // switched on but not running: HyperOS doesn't restart it after an update (Receiver.restore does, once allowed)
        else if (Receiver.running == null && checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != android.content.pm.PackageManager.PERMISSION_GRANTED) root += pill(R.drawable.ic_phone, "Receiving stopped after an update: switch Joint Remote off and on") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        if (sharedLink == null && receiving()) root += pill(R.drawable.ic_phone, if (es()) "Luna y Home Assistant" else "Luna and Home Assistant") { lunaSettings() }
        // the remotes: stacked when the screen is upright; turned, two side by side per row, a screen-high row each
        devices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val strip = if (landscape()) ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = true; addView(devices) }
        else HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(devices) }
        if (landscape() && sharedLink == null) {
            // turned: the remotes take the whole screen, their OK buttons on its middle line; the title floats on top
            setContentView(FrameLayout(this).apply {
                addView(strip, FrameLayout.LayoutParams(-1, -1))
                addView(root, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            })
            devices.layoutParams = FrameLayout.LayoutParams(-1, -2)
        } else {
            root += strip
            setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) }) // no background: the wallpaper shows through
        }
        sharedLink?.let { status.text = it }
        Me.peers(this).forEach { open += it.id } // every remote open, side by side; tap a name to fold it
        showDevices()
    }

    // full screen, the same rule as Joint Launcher: both bars hidden; a swipe from the edge shows them for a moment;
    // re-applied whenever we get focus back (after dialogs, the keyboard, the shade or another app)
    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) hideBars(window)
    }

    @Suppress("DEPRECATION")
    private fun hideBars(w: android.view.Window) {
        if (Build.VERSION.SDK_INT >= 30) w.insetsController?.run {
            hide(android.view.WindowInsets.Type.systemBars())
            systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    /** Dialogs have their own window: hide the bars there too, so they don't flash in while one is open. */
    private fun AlertDialog.Builder.showFullScreen() = create().apply { setOnShowListener { window?.let(::hideBars) }; show() }

    override fun onStart() {
        super.onStart()
        showing = this
        // one search for the whole app, never restarted: on one phone the activity reset several times at start-up,
        // and a found device that answered between restarts never reached the new search
        if (discovery == null) discovery = Discovery(applicationContext) { f ->
            android.os.Handler(android.os.Looper.getMainLooper()).post { found[f.id] = f; showing?.showDevices() } // all on the main thread
        }.also { it.start() }
        showDevices()
    }
    override fun onStop() { if (showing === this) showing = null; super.onStop() }
    override fun onDestroy() { io.shutdown(); super.onDestroy() } // TV connections stay open in Control for the watch

    private fun receiving(): Boolean {
        if (Receiver.running != null) return true
        // Android 16 (LineageOS 23.2) can hand a normal app an empty ENABLED_ACCESSIBILITY_SERVICES; the manager still knows
        val am = getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (am.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.let { s -> s.packageName == packageName && s.name == Receiver::class.java.name } }) return true
        val me = ComponentName(this, Receiver::class.java).flattenToString()
        return Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').contains(me)
    }

    // ---- devices ----

    /** Stacked: a remote as wide as the screen, up to 420 dp. */
    private fun cardWidth() = minOf(420, resources.configuration.screenWidthDp - 32)

    /** Side by side: the height left under the title, or the remote's share of the width beside its name column, up to 420 dp. */
    private fun sideBySideSize(): Int {
        val c = resources.configuration
        val n = Me.peers(this).count { it.id in open }.coerceIn(1, 2) // two per row
        return minOf(420, c.screenHeightDp - 40, (c.screenWidthDp - 32) / n - SIDE - 16)
    }

    private fun landscape() = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    private fun showDevices() {
        devices.removeAllViews()
        val paired = Me.peers(this).associateBy { it.id }
        val ids = (paired.keys + found.keys).distinct()
        ids.forEachIndexed { index, id ->
            val p = paired[id]; val f = found[id]
            val kind = p?.kind ?: f?.kind
            val icon = when (kind) { "tv" -> R.drawable.ic_tv; "tablet" -> R.drawable.ic_tablet; else -> R.drawable.ic_phone }
            val note = when { p == null -> "Tap to pair"; f == null -> "Not seen on this Wi-Fi"; else -> null }
            val unfolded = p != null && id in open && sharedLink == null
            val onTap = {
                when {
                    p == null -> pair(f!!)
                    sharedLink != null -> sendShared(p)
                    else -> { if (!open.remove(id)) open += id; showDevices() }
                }
            }
            if (landscape()) {
                // turned: the device's name and its link icons in a slim column beside the remote, so the remote gets the height
                val side = column().apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    addView(round(icon, if (unfolded) "Fold ${p?.name}" else (p?.name ?: f!!.name)) { onTap() }
                        .apply { if (p != null) movable(p, this) })
                    addView(label(p?.name ?: f!!.name, 12f).apply { isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(SIDE), -2))
                    note?.let { addView(label(it, 11f).apply { setTextColor(GREY); gravity = Gravity.CENTER }, LinearLayout.LayoutParams(dp(SIDE), -2)) }
                    if (unfolded) links(p!!).forEach { addView(it) }
                    if (unfolded) music(p!!, 36).chunked(2).forEach { two -> addView(row(*two.toTypedArray())) }
                }
                // the device buttons go to the screen's top corners: the last remote mirrors, its column on the right
                val last = index % 2 == 1 // the second of a row mirrors
                val card = LinearLayout(this).apply {
                    setPadding(0, dp(16), 0, dp(16))
                    if (!last) addView(side, LinearLayout.LayoutParams(dp(SIDE), -2))
                    if (unfolded) { val w = sideBySideSize(); addView(face(p!!, w) { typeDialog(p) }, LinearLayout.LayoutParams(dp(w), dp(w)).apply { gravity = Gravity.CENTER_VERTICAL }) }
                    if (last) addView(side, LinearLayout.LayoutParams(dp(SIDE), -2))
                    if (p != null) dropOn(p, side)
                }
                // each remote centred in an equal share of the width: as far apart as the screen allows
                val row = if (index % 2 == 0) LinearLayout(this).also { devices.addView(it, LinearLayout.LayoutParams(-1, resources.displayMetrics.heightPixels)) }
                    else devices.getChildAt(devices.childCount - 1) as LinearLayout
                row.addView(FrameLayout(this).apply { addView(card, FrameLayout.LayoutParams(-2, -1, if (last) Gravity.END else Gravity.START)) },
                    LinearLayout.LayoutParams(0, -1, 1f))
            } else {
                val card = column()
                devices.addView(card, LinearLayout.LayoutParams(dp(cardWidth()), -2).apply { bottomMargin = dp(32) })
                val head = header(icon, p?.name ?: f!!.name, note, unfolded) { onTap() }.apply { if (p != null) movable(p, card) }
                card += head
                if (p != null) card.dropOn(p, head)
                if (unfolded) card += remote(p!!)
            }
        }
        if (paired.isEmpty() && found.isEmpty()) devices += label("Looking for devices with Joint Remote on this Wi-Fi…", 15f).apply { setTextColor(GREY) }
    }

    /** Hold to drag this device's remote to a new place in the list. */
    private fun View.movable(p: Peer, shadow: View) = setOnLongClickListener {
        shadow.startDragAndDrop(null, View.DragShadowBuilder(shadow), p.id, 0); true
    }

    /** A device's remote as a drop place: the dragged one moves here; let go on itself for the menu (Forget). */
    private fun View.dropOn(p: Peer, anchor: View) = setOnDragListener { _, e ->
        val from = e.localState as? String ?: return@setOnDragListener false
        if (e.action == android.view.DragEvent.ACTION_DROP) {
            if (from == p.id) android.widget.PopupMenu(this@MainActivity, anchor).apply {
                menu.add("Forget ${p.name}"); setOnMenuItemClickListener { forget(p); true }; show()
            } else { Me.move(this@MainActivity, from, p.id); RemoteWidget.redrawAll(this@MainActivity); showDevices() }
        }
        true
    }

    private fun forget(p: Peer) = AlertDialog.Builder(this).setMessage("Forget ${p.name}?")
        .setPositiveButton("Forget") { _, _ -> Me.forget(this, p.id); open -= p.id; Control.forget(p.id); RemoteWidget.redrawAll(this); showDevices() }
        .setNegativeButton("Cancel", null).showFullScreen()

    private fun pair(f: Found) = background("Pairing with ${f.name}") {
        Client.pairStart(f)
        runOnUiThread {
            ask("Pair with ${f.name}", "The 6-digit code on its screen", InputType.TYPE_CLASS_NUMBER) { code ->
                background("Pairing") {
                    val p = Client.pairFinish(this, f, code)
                    runOnUiThread { if (sharedLink != null) sendShared(p) else { open += p.id; showDevices() } }
                }
            }
        }
    }

    private fun sendShared(p: Peer) = background("Sending the link") {
        Client.link(this, p, sharedLink!!); runOnUiThread { toast("Sent to ${p.name}"); finish() }
    }

    // ---- one device's remote ----

    /** One device's remote, stacked: the ring (see [face]), then the text box, then round icons for links and files. */
    private fun remote(p: Peer) = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL; setPadding(0, dp(8), 0, dp(20))
        val w = cardWidth()
        val text = EditText(context).apply {
            hint = "Type to send"; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEND
            setTextColor(Color.WHITE); setHintTextColor(GREY); background = shape(SURFACE, dp(28).toFloat()); setPadding(dp(20), 0, dp(20), 0)
        }
        addView(face(p, w) { text.requestFocus(); getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(text, 0) },
            LinearLayout.LayoutParams(dp(w), dp(w)))

        // type here, send it all at once into the field that has focus on the other device
        fun sendText() { val t = text.text.toString(); if (t.isNotEmpty()) background("Sending text to ${p.name}") { Client.text(this@MainActivity, p, t); runOnUiThread { text.setText("") } } }
        text.setOnEditorActionListener { _, a, _ -> (a == EditorInfo.IME_ACTION_SEND).also { if (it) sendText() } }
        this += LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, dp(4))
            addView(text, LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginEnd = dp(4) })
            addView(round(R.drawable.ic_send, "Send text") { sendText() })
        }
        this += row(*links(p).toTypedArray())
        this += row(*music(p, 52).toTypedArray())
    }

    /**
     * The remote itself, [w] dp square and laid out like the watch's: the D-pad and OK in the middle, a ring of eight round
     * buttons around it (clockwise from the top: play/pause, Vol +, next, Vol − (hold to mute), keyboard, Back, previous, Home).
     */
    private fun face(p: Peer, w: Int, onType: () -> Unit) = FrameLayout(this).apply {
        addView(dpad(p, w * 56 / 100), FrameLayout.LayoutParams(dp(w * 56 / 100), dp(w * 56 / 100), Gravity.CENTER))
        val ring = w / 2f - RING / 2f - 4
        fun at(deg: Int, v: View) {
            addView(v, FrameLayout.LayoutParams(dp(RING), dp(RING), Gravity.CENTER))
            v.translationX = resources.displayMetrics.density * ring * kotlin.math.sin(Math.toRadians(deg.toDouble())).toFloat()
            v.translationY = -resources.displayMetrics.density * ring * kotlin.math.cos(Math.toRadians(deg.toDouble())).toFloat()
        }
        at(180, round(R.drawable.ic_keyboard, "Type") { onType() })
        at(45, round(R.drawable.ic_vol_up, "Volume up") { press(p, "volume_up") })
        at(90, round(R.drawable.ic_next, "Next") { press(p, "next") })
        at(135, round(R.drawable.ic_vol_down, "Volume down, hold to mute") { press(p, "volume_down") }.apply {
            setOnLongClickListener { press(p, "mute"); performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); true }
        })
        at(0, round(R.drawable.ic_play_pause, "Play or pause") { press(p, "play_pause") })
        at(225, round(R.drawable.ic_back, "Back") { press(p, "back") })
        at(270, round(R.drawable.ic_prev, "Previous") { press(p, "previous") })
        at(315, round(R.drawable.ic_home, "Home") { press(p, "home") })
    }

    /** Links and files, as round icons (hold one to see what it does). */
    private fun links(p: Peer) = buildList<View> {
        add(round(R.drawable.ic_link_send, "Paste & send link") {
            clipboardText()?.let { l -> background("Sending the link") { Client.link(this@MainActivity, p, l); runOnUiThread { toast("Copied on ${p.name}") } } }
        })
        if (p.kind == "tv") add(round(R.drawable.ic_open, "Paste & open on the TV") { clipboardText()?.let { l -> tvKeys(p) { it.open(l) } } })
        if (blip()) add(round(R.drawable.ic_file_up, "Send a file with Blip") {
            filesFor = p
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), PICK)
        })
    }

    /**
     * The music row: open Flux Music / projectM there, and projectM's previous / lock / next.
     * Every device gets the open buttons; one without the app answers "not installed here".
     */
    private fun music(p: Peer, size: Int = 64) = buildList<View> {
        val es = java.util.Locale.getDefault().language == "es" // shortcut: follows the device language, no picker yet
        fun b(icon: Int, en: String, esp: String, send: () -> Unit) = add(round(icon, if (es) esp else en, size) { background(if (es) esp else en) { send() } })
        b(R.drawable.ic_flux, "Open Flux Music", "Abrir Flux Music") { Client.launch(this@MainActivity, p, "flux_music") }
        b(R.drawable.ic_projectm, "Open projectM", "Abrir projectM") { Client.launch(this@MainActivity, p, "projectm") }
        // projectM now runs on every device (computers, tablet, phones; the TV soon)
        b(R.drawable.ic_vis_prev, "Previous visual", "Visual anterior") { Client.vis(this@MainActivity, p, "prev") }
        b(R.drawable.ic_vis_lock, "Lock or unlock the visual", "Bloquear o desbloquear el visual") { Client.vis(this@MainActivity, p, "lock") }
        b(R.drawable.ic_vis_next, "Next visual", "Siguiente visual") { Client.vis(this@MainActivity, p, "next") }
    }

    /** Side by side there's no room for a text box: the keyboard button asks for the text instead. */
    private fun typeDialog(p: Peer) =
        ask("Type for ${p.name}", "Sent in one go to the focused field", InputType.TYPE_CLASS_TEXT) { t ->
            if (t.isNotEmpty()) background("Sending text to ${p.name}") { Client.text(this, p, t) }
        }

    /** The round D-pad: four arrows and OK in the middle, scaled to [size] dp. */
    private fun dpad(p: Peer, size: Int) = FrameLayout(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(SURFACE) }
        val a = size * 30 / 100
        fun arrow(icon: Int, desc: String, key: String, g: Int) =
            addView(round(icon, desc, fill = Color.TRANSPARENT) { press(p, key) }, FrameLayout.LayoutParams(dp(a), dp(a), g))
        arrow(R.drawable.ic_up, "Up", "up", Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        arrow(R.drawable.ic_down, "Down", "down", Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        arrow(R.drawable.ic_left, "Left", "left", Gravity.START or Gravity.CENTER_VERTICAL)
        arrow(R.drawable.ic_right, "Right", "right", Gravity.END or Gravity.CENTER_VERTICAL)
        addView(TextView(context).apply {
            text = "OK"; textSize = 18f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; contentDescription = "OK"
            background = ripple(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(RAISED); setStroke(resources.displayMetrics.density.times(1.5f).toInt(), Accent.color(context)) }) // a thin ring in the A.R.T. accent
            setOnClickListener { press(p, "center") }
        }, FrameLayout.LayoutParams(dp(size * 38 / 100), dp(size * 38 / 100), Gravity.CENTER))
    }

    private fun press(p: Peer, k: String) {
        if (p.kind == "tv") tvKeys(p) { it.key(Control.KEYS.getValue(k)) } else background(null) { Control.key(this, p, k) }
    }

    /** Runs [then] on the TV's key connection, pairing with Google's remote service first if needed. */
    private fun tvKeys(p: Peer, then: (Atv.Session) -> Unit) {
        if (!Atv.paired(this, p.host)) return pairTv(p) { tvKeys(p, then) }
        background(null) { then(Control.tv(this, p) { e -> runOnUiThread { status.text = "${p.name}: ${e?.message}" } }) }
    }

    private fun pairTv(p: Peer, done: () -> Unit) {
        val pairing = Atv.Pairing(this, p.host)
        background("Asking ${p.name} for its remote code") {
            pairing.start()
            runOnUiThread {
                fun prompt() {
                    ask("TV remote pairing", "The 6 letters and digits on the TV", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, onCancel = pairing::cancel) { code ->
                        background("Pairing the TV remote") {
                            val ok = pairing.finish(code)
                            runOnUiThread { if (ok) { toast("TV remote paired"); done() } else { toast("That code doesn't match, try again"); prompt() } }
                        }
                    }
                }
                prompt()
            }
        }
    }

    // ---- links and files ----

    private fun clipboardText(): String? {
        val t = getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        return t?.let(::linkIn) ?: null.also { toast("No link on the clipboard") }
    }

    private fun linkIn(text: String) = Regex("https?://\\S+").find(text)?.value

    private fun blip() = runCatching { packageManager.getPackageInfo(BLIP, 0) }.isSuccess

    @Deprecated("plain Activity API")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (request != PICK || result != RESULT_OK || data == null) return
        val uris = data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        if (uris.isEmpty()) return
        // Blip's own share screen picks the device; we only hand it the files
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
        startActivity(send.setType(contentResolver.getType(uris[0]) ?: "*/*").setPackage(BLIP).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        filesFor?.let { status.text = "In Blip, pick ${it.name}" }
    }

    // ---- Luna and Home Assistant: the reaction setting and pairing with HA's art_player (see Ha) ----

    private fun es() = java.util.Locale.getDefault().language == "es"

    private fun lunaSettings() {
        val box = column().apply { setPadding(dp(24), dp(8), dp(24), 0) }
        box += android.widget.Switch(this).apply {
            text = if (es()) "Reacción visual en este dispositivo" else "Visual reaction on this device"
            isChecked = Ha.reaction(this@MainActivity); setOnCheckedChangeListener { _, on -> Ha.setReaction(this@MainActivity, on) }
        }
        box += TextView(this).apply {
            setPadding(0, dp(16), 0, 0)
            // the token is never shown: Home Assistant gets it through /ha/pair after an Allow on this screen
            text = (if (Ha.armed(this@MainActivity)) (if (es()) "Listo para emparejar: añade este dispositivo en A.R.T. Player y pulsa Permitir aquí." else "Ready to pair: add this device in A.R.T. Player, then tap Allow here.")
                else (if (es()) "Emparejado con Home Assistant." else "Paired with Home Assistant.")) +
                "\n\n" + (Ha.base(this@MainActivity)?.let { (if (es()) "Home Assistant conectado: " else "Home Assistant connected: ") + it }
                    ?: if (es()) "Home Assistant todavía no se ha conectado." else "Home Assistant hasn't connected yet.")
        }
        AlertDialog.Builder(this).setTitle(if (es()) "Luna y Home Assistant" else "Luna and Home Assistant").setView(box)
            .setPositiveButton(if (es()) "Emparejar de nuevo" else "Pair again") { _, _ ->
                Ha.setArmed(this, true)
                toast(if (es()) "Home Assistant puede emparejarse de nuevo" else "Home Assistant can pair again")
            }
            .setNegativeButton(if (es()) "Cerrar" else "Close", null)
            .showFullScreen()
    }

    // ---- small helpers ----

    private fun background(what: String?, work: () -> Unit) {
        what?.let { status.text = "$it…" }
        runCatching { io.execute { runCatching(work).onFailure { e -> android.util.Log.w("JointRemote", "${what ?: "action"} failed", e); runOnUiThread { val m = e.message ?: e.toString(); status.text = m; if (what != null) Toast.makeText(this, m, Toast.LENGTH_LONG).show() } }.onSuccess { if (what != null) runOnUiThread { status.text = "" } } } }
    }

    private fun ask(title: String, hint: String, type: Int, onCancel: () -> Unit = {}, onCode: (String) -> Unit) {
        val input = EditText(this).apply { this.hint = hint; inputType = type; gravity = Gravity.CENTER; textSize = 24f }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("OK") { _, _ -> onCode(input.text.toString()) }
            .setNegativeButton("Cancel") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .showFullScreen()
    }

    /** A device's title bar: tap to fold its remote open or shut. */
    private fun header(icon: Int, name: String, note: String?, unfolded: Boolean, onClick: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(14), dp(16), dp(14)); minimumHeight = dp(76) // same height with or without a note, so remotes side by side line up
        background = ripple(shape(SURFACE, dp(20).toFloat()))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) }
        addView(ImageView(context).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(26), dp(26)))
        addView(column().apply {
            setPadding(dp(16), 0, 0, 0)
            addView(label(name, 18f))
            note?.let { addView(label(it, 13f).apply { setTextColor(GREY) }) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (note != "Tap to pair") addView(ImageView(context).apply { setImageResource(if (unfolded) R.drawable.ic_up else R.drawable.ic_down); imageTintList = ColorStateList.valueOf(GREY) }, LinearLayout.LayoutParams(dp(24), dp(24)))
        setOnClickListener { onClick() }
    }

    private fun round(icon: Int, desc: String, size: Int = 64, fill: Int = SURFACE, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(icon); contentDescription = desc; tooltipText = desc; scaleType = ImageView.ScaleType.CENTER
        background = ripple(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill) })
        val gap = if (size < 64) 6 else 10 // smaller buttons sit closer, so a music row fits a phone's width
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { setMargins(dp(gap), dp(6), dp(gap), dp(6)) }
        setOnClickListener { onClick() }
    }

    private fun pill(icon: Int, text: String, onClick: () -> Unit) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), 0, dp(20), 0)
        background = ripple(shape(SURFACE, dp(28).toFloat()))
        layoutParams = LinearLayout.LayoutParams(-1, dp(56)).apply { setMargins(0, dp(6), 0, dp(6)) }
        addView(ImageView(context).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(22), dp(22)))
        addView(label(text, 16f).apply { setPadding(dp(16), 0, 0, 0) })
        setOnClickListener { onClick() }
    }

    private fun shape(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }
    private fun ripple(d: GradientDrawable) = RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), d, null)
    private fun label(s: String, size: Float) = TextView(this).apply { text = s; textSize = size; setTextColor(Color.WHITE) }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row(vararg v: View) = LinearLayout(this).apply { gravity = Gravity.CENTER; v.forEach(::addView) }
    private operator fun ViewGroup.plusAssign(v: View) = addView(v)

    companion object {
        private val found = LinkedHashMap<String, Found>() // what the search has seen so far (main thread only)
        private var discovery: Discovery? = null
        @Volatile private var showing: MainActivity? = null
        private const val PICK = 1
        private const val BLIP = "net.blip.android"
        private const val SURFACE = 0xFF1C1C1E.toInt() // buttons and cards on the black background
        private const val RAISED = 0xFF2C2C2E.toInt()
        private const val GREY = 0xFF8E8E93.toInt()
        private const val RING = 52 // the ring's buttons, in dp
        private const val SIDE = 96 // side by side: the column with the device's name and link icons, in dp
    }
}
