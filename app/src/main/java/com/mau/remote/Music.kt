package com.mau.remote

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.audiofx.Visualizer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/*
 * The music sharing for Flux Music and projectM, moved here from Flux Music's MusicSender (art-flux-tablet): Android
 * 14+ refuses Flux's microphone service when it starts in the background, while Joint Remote's Receiver is always
 * running. Whatever this device plays becomes FXM1 (levels) and FXW1 (wave) packets on UDP 47777, to the LAN and to
 * this device itself. It listens only while something plays, and sends nothing in silence. Needs RECORD_AUDIO.
 */

/** Same normalisation as flux-listener's Analyzer, for [rate] updates a second instead of 60. */
class Levels(rate: Float) {
    private val per60 = 60f / rate
    private val peakFall = 0.9995f.pow(per60)
    private val up = 1f - 0.4f.pow(per60)
    private val down = 1f - 0.85f.pow(per60)
    private val peaks = FloatArray(4) { 1e-3f }
    val env = FloatArray(4)

    /** [raw]: bass, mid, treble, loudness magnitudes in any unit. */
    fun step(raw: FloatArray): FloatArray {
        for (i in 0..3) {
            peaks[i] = max(max(raw[i], peaks[i] * peakFall), 1e-4f)
            val n = (raw[i] / peaks[i]).coerceIn(0f, 1f)
            env[i] += (n - env[i]) * if (n > env[i]) up else down
        }
        return env
    }
}

object Music {
    private const val PORT = 47777
    private const val WAVE_RATE = 44100 // what FXW1 says; projectM resamples

    /** Visualizer FFT bytes (DC, Nyquist, then re/im pairs) at [rateHz] → bass 20–250, mid 250–4k, treble 4k–16k, loudness. */
    fun bands(fft: ByteArray, rateHz: Float): FloatArray {
        val n = fft.size // capture size; bins are rate/n Hz apart
        val hz = rateHz / n
        fun band(lo: Float, hi: Float): Float {
            val a = max(1, (lo / hz).toInt()); val b = minOf(n / 2, (hi / hz).toInt())
            if (b <= a) return 0f
            var sum = 0f
            for (k in a until b) { val m = hypot(fft[2 * k].toFloat(), fft[2 * k + 1].toFloat()); sum += m * m }
            return sqrt(sum / (b - a))
        }
        return floatArrayOf(band(20f, 250f), band(250f, 4000f), band(4000f, 16000f), band(20f, 16000f))
    }

    /** "FXM1" + bass, mid, treble, loudness as LE f32. */
    fun levelsPacket(l: FloatArray): ByteArray = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        .put("FXM1".toByteArray()).apply { l.forEach { putFloat(it) } }.array()

    /** "FXW1" + LE u32 sample rate + the Visualizer's unsigned 8-bit wave as LE i16. */
    fun wavePacket(w: ByteArray): ByteArray = ByteBuffer.allocate(8 + 2 * w.size).order(ByteOrder.LITTLE_ENDIAN)
        .put("FXW1".toByteArray()).putInt(WAVE_RATE).apply { w.forEach { putShort((((it.toInt() and 0xff) - 128) * 256).toShort()) } }.array()

    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var viz: Visualizer? = null
    private var socket: DatagramSocket? = null
    private val targets by lazy { listOf("255.255.255.255", "127.0.0.1").map { InetAddress.getByName(it) } } // the LAN (limited broadcast), and this device's own Flux / projectM
    @Volatile private var lastSound = 0L

    /** From the Receiver's start: watches for playback once a second. Without RECORD_AUDIO it does nothing. */
    @Synchronized
    fun start(c: Context) {
        if (thread != null) return
        if (c.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w("JointRemote", "music sharing off: RECORD_AUDIO isn't granted"); return
        }
        val t = HandlerThread("music-share").apply { start() }; thread = t
        val h = Handler(t.looper); handler = h
        h.post { socket = runCatching { DatagramSocket().apply { broadcast = true } }.getOrNull(); watch(c.applicationContext) }
    }

    @Synchronized
    fun stop() {
        val h = handler ?: return
        h.removeCallbacksAndMessages(null)
        h.post { viz?.release(); viz = null; socket?.close(); socket = null; thread?.quitSafely() }
        thread = null; handler = null
    }

    private fun watch(c: Context) {
        val am = c.getSystemService(AudioManager::class.java)
        // isMusicActive alone stays false on the Xiaomi TV while Jellyfin plays; its media player is listed, though
        val playing = am.isMusicActive || (Build.VERSION.SDK_INT >= 26 && am.activePlaybackConfigurations.any {
            it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA || it.audioAttributes.usage == AudioAttributes.USAGE_GAME })
        if (playing && viz == null) viz = open()
        if (!playing && viz != null) { viz?.release(); viz = null }
        handler?.postDelayed({ watch(c) }, 1000)
    }

    private fun send(p: ByteArray) { val s = socket ?: return; targets.forEach { runCatching { s.send(DatagramPacket(p, p.size, it, PORT)) } } }

    private fun open(): Visualizer? = runCatching {
        Visualizer(0).apply {
            enabled = false
            captureSize = Visualizer.getCaptureSizeRange()[1]
            scalingMode = Visualizer.SCALING_MODE_NORMALIZED // the same levels at any volume, where the device allows it
            val rate = Visualizer.getMaxCaptureRate() // mHz, about 20 updates a second
            val levels = Levels(rate / 1000f)
            fun sounding() = System.nanoTime() - lastSound < 1_000_000_000L
            setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, r: Int) { if (w != null && sounding()) send(wavePacket(w)) }
                override fun onFftDataCapture(v: Visualizer?, fft: ByteArray, samplingRate: Int) {
                    val raw = bands(fft, samplingRate / 1000f)
                    if (raw[3] > 0.5f) lastSound = System.nanoTime() // all-zero FFTs: paused, muted, or a device that hides its output
                    val l = levels.step(raw)
                    if (sounding()) send(levelsPacket(l))
                }
            }, rate, true, true)
            enabled = true
            Log.i("JointRemote", "music sharing: listening to the output mix at ${rate / 1000f} Hz")
        }
    }.onFailure { Log.e("JointRemote", "music sharing: no Visualizer on the output mix", it) }.getOrNull()
}
