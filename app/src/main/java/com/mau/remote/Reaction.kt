package com.mau.remote

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView

/**
 * The visual reaction (PTT plan, 0.55): the «pensando» / answering videos in a not-touchable accessibility
 * overlay over whatever is on screen, while HA or a launcher says so, and while an answer plays. Only when this
 * device's reaction setting is on. Silent and without audio focus: taking focus would drop SendspinDroid from its group.
 * Without a cached video it shows a small text pill instead.
 */
class Reaction(private val s: AccessibilityService) {
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var shown = "off"
    private var shownAt: android.graphics.Rect? = null

    /**
     * Where the launcher wants it (screen px, e.g. the empty area beside its PTT tile; the owner: "next to the button").
     * Set by a launcher's reaction call with x/y/w/h, cleared by one without; HA's react and the answers keep it.
     */
    @Volatile var place: android.graphics.Rect? = null
    /** The launcher's button centre (screen px): the reaction grows out of it and shrinks back into it. */
    @Volatile var from: android.graphics.Point? = null

    fun show(state: String): Boolean = main.post {
        val want = if (Ha.reaction(s)) state else "off"
        val at = place
        if (want == shown && at == shownAt) return@post
        val origin = from
        if (want == "off" && view != null && at != null && origin != null && shownAt == at) { // shrink back into the button, then go
            val old = view!!; view = null; shown = "off"; shownAt = null
            old.animate().scaleX(0f).scaleY(0f).alpha(0f).setDuration(200).withEndAction {
                runCatching { s.getSystemService(WindowManager::class.java).removeView(old) }; if (view == null) { mp?.release(); mp = null }
            }.start()
            return@post
        }
        remove()
        shown = want; shownAt = at
        if (want == "off") return@post
        val (w, h) = if (at != null) fit(at.width(), at.height()) else width().let { it to it * 9 / 16 }
        val key = Reaction.video(want)
        val inner = key?.let { Clips.alphaFile(s, WHO, it) }?.takeIf { android.os.Build.VERSION.SDK_INT >= 28 }?.let { animated(it, w, h) }
            ?: key?.let { Clips.reactionFile(s, WHO, it) }?.let { player(it, w, h) } ?: pill(want)
        val v = FrameLayout(s).apply { addView(inner, FrameLayout.LayoutParams(if (inner is TextView) -2 else w, if (inner is TextView) -2 else h, Gravity.CENTER)) }
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or // TextureView needs it
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS // x/y are screen px
        val lp = if (at != null) WindowManager.LayoutParams(at.width(), at.height(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.TOP or Gravity.START; x = at.left; y = at.top }
        else WindowManager.LayoutParams(width(), WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, flags, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = (48 * s.resources.displayMetrics.density).toInt() }
        if (at != null && origin != null) { // grow out of the button, ~250 ms
            v.pivotX = (origin.x - at.left).toFloat(); v.pivotY = (origin.y - at.top).toFloat()
            v.scaleX = 0f; v.scaleY = 0f; v.alpha = 0f
            v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(250).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        runCatching { s.getSystemService(WindowManager::class.java).addView(v, lp); view = v }
        // a lost "off" must not leave it on screen: thinking ends within HA's 30 s question limit plus the answer
        main.postDelayed({ if (view === v) show("off") }, if (want == "thinking") 60_000 else 180_000)
    }

    private fun width() = (minOf(s.resources.displayMetrics.widthPixels, s.resources.displayMetrics.heightPixels) * (if (Me.kind(s) == "phone") 0.9 else 0.6)).toInt()

    fun remove() {
        view?.let { runCatching { s.getSystemService(WindowManager::class.java).removeView(it) } }
        view = null; shown = "off"; shownAt = null
        mp?.release(); mp = null
    }

    private var mp: MediaPlayer? = null

    /** A transparent animated WebP: drawn as is, no key needed. */
    @android.annotation.TargetApi(28)
    private fun animated(f: java.io.File, w: Int, h: Int): View? = runCatching {
        val d = android.graphics.ImageDecoder.decodeDrawable(android.graphics.ImageDecoder.createSource(f))
        (d as? android.graphics.drawable.AnimatedImageDrawable)?.apply { repeatCount = android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE; start() }
        android.widget.ImageView(s).apply { setImageDrawable(d); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }
    }.getOrNull()

    /**
     * A silent looping MediaPlayer on a TextureView (a plain MediaPlayer never asks for audio focus). The dark
     * background is keyed out on every device (the owner: "the reactions should be transparent"), see [KEY].
     */
    private fun player(f: java.io.File, w: Int, h: Int): View {
        val tv = TextureView(s)
        tv.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = ColorMatrixColorFilter(KEY) })
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                mp?.release()
                mp = runCatching { MediaPlayer().apply {
                    setDataSource(f.path); setSurface(Surface(st)); isLooping = true; setVolume(0f, 0f)
                    setOnPreparedListener { it.start() }; setOnErrorListener { _, _, _ -> true } // a broken file just shows nothing
                    prepareAsync()
                } }.getOrNull()
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { mp?.release(); mp = null; return true }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        return tv
    }

    private fun pill(state: String): View = TextView(s).apply {
        text = text(state, java.util.Locale.getDefault().language == "es"); textSize = 20f; gravity = Gravity.CENTER
        setTextColor(0xFFFFFFFF.toInt()); setPadding(40, 24, 40, 24)
        background = GradientDrawable().apply { setColor(0xE0202020.toInt()); cornerRadius = 60f }
    }

    companion object {
        const val WHO = "luna"

        /** The biggest 16:9 (the reaction videos) that fits in w×h. */
        fun fit(w: Int, h: Int): Pair<Int, Int> { val vw = minOf(w, h * 16 / 9); return vw to vw * 9 / 16 }

        /**
         * Luminance to alpha, colours kept: alpha = 3·(0.30R + 0.59G + 0.11B) − 0.30. The videos' dark purple sky
         * (≈ 0.06) goes clear, the moon, the coloured ring and the white name/action stay; faint stars fade.
         */
        val KEY = floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0.9f, 1.77f, 0.33f, 0f, -76.5f,
        )

        /** What [KEY] does to one colour's alpha, 0–1 (for the tests). */
        fun keyedAlpha(r: Int, g: Int, b: Int): Float = ((KEY[15] * r + KEY[16] * g + KEY[17] * b + KEY[19]) / 255f).coerceIn(0f, 1f)

        /** The manifest's reaction key for a state: the videos are greeting, pensando and working. */
        fun video(state: String): String? = when (state) { "thinking" -> "pensando"; "answering" -> "working"; else -> null }

        fun text(state: String, es: Boolean): String = when (state) {
            "thinking" -> if (es) "Luna está pensando…" else "Luna is thinking…"
            else -> if (es) "Luna responde…" else "Luna is answering…"
        }
    }
}
