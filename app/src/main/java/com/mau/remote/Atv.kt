package com.mau.remote

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.math.BigInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/**
 * Google TV's own remote protocol (v2: what the Google TV phone app and Home Assistant's Android TV Remote use).
 * TLS with our own client certificate; pairing once on port 6467 (the TV shows a 6-character code), then key
 * presses on 6466. They're real key events, so the D-pad works in every TV app, which an accessibility service on
 * Android 11 can't do. Key codes are Android's KeyEvent codes.
 */
object Atv {
    private const val ALIAS = "atv-own" // "atv-client" (sign-only, TLS 1.3 couldn't use it), then "atv-tls" (same identity on every device)

    /** Our client certificate: an RSA key that never leaves the Android Keystore, made on first use. */
    private fun clientKey(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(
                    // TLS 1.3's RSA-PSS signature reaches the Keystore as raw RSA ("NoPadding" decrypt), so the key allows that too
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(2048)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(false)
                        .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                        .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS)
                        // each device its own name and serial: the TV keeps one remote per identity, so equal ones replaced each other
                        .setCertificateSubject(X500Principal("CN=atvremote-" + java.util.UUID.randomUUID()))
                        .setCertificateSerialNumber(BigInteger(63, java.security.SecureRandom()))
                        .build()
                )
            }.generateKeyPair()
        }
        return ks.getKey(ALIAS, null) as PrivateKey to ks.getCertificate(ALIAS) as X509Certificate
    }

    /** TLS to the TV. The TV's certificate is self-signed, so we accept it and pin it after pairing (see [pinned]). */
    private fun connect(host: String, port: Int): SSLSocket {
        val (key, cert) = clientKey()
        val km = object : X509KeyManager {
            override fun chooseClientAlias(t: Array<out String>?, i: Array<out Principal>?, s: Socket?) = ALIAS
            override fun getCertificateChain(a: String?) = arrayOf(cert)
            override fun getPrivateKey(a: String?) = key
            override fun getClientAliases(t: String?, i: Array<out Principal>?) = arrayOf(ALIAS)
            override fun chooseServerAlias(t: String?, i: Array<out Principal>?, s: Socket?) = null
            override fun getServerAliases(t: String?, i: Array<out Principal>?) = null
        }
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
            override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(arrayOf(km), arrayOf(tm), null) }
        val raw = Socket().apply { connect(InetSocketAddress(host, port), 4000); soTimeout = 0 }
        return (ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket).apply { startHandshake() }
    }

    private fun serverCert(s: SSLSocket) = s.session.peerCertificates[0] as X509Certificate
    private fun fingerprint(c: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString("") { "%02x".format(it) }
    private fun prefs(c: Context) = c.getSharedPreferences("atv", Context.MODE_PRIVATE)
    fun paired(c: Context, host: String) = prefs(c).contains(host)

    /** The TV's certificate must be the one it had when we paired; a different one means pair again. */
    private fun pinned(c: Context, host: String, s: SSLSocket) {
        if (prefs(c).getString(host, null) != fingerprint(serverCert(s))) { s.close(); error("the TV's certificate changed: pair it again") }
    }

    // pairing messages ride in an envelope with the protocol version and a status (200 = OK)
    private fun envelope(field: Int, m: Pb) = Pb().int(1, 2).int(2, 200).msg(field, m)
    private fun expect(s: SSLSocket, field: Int): Pb.Read {
        val r = Pb.read(s.inputStream) ?: error("the TV closed the connection")
        val status = r.int(2)
        if (status != 200L) error(if (status == 402L) "wrong code" else "the TV refused pairing (status $status)")
        if (!r.has(field)) error("unexpected answer from the TV")
        return r
    }

    /** Pairing, part 1: after this returns, the TV shows a 6-character code. */
    class Pairing(private val c: Context, private val host: String) {
        private var s: SSLSocket? = null
        private val hex = Pb().int(1, 3).int(2, 6) // encoding: hexadecimal, 6 symbols

        fun start() {
            // the TV may never answer a step: give up after 20 s instead of blocking the app's one work thread for good
            val s = connect(host, 6467).also { it.soTimeout = 20_000; s = it }
            // the TV's pairing service serves one phone at a time: never leave it waiting on a failed attempt
            runCatching { steps(s) }.onFailure { cancel(); throw it }
        }

        private fun steps(s: SSLSocket) {
            Pb.write(s.outputStream, envelope(10, Pb().str(1, "atvremote").str(2, "Joint Remote"))) // pairing request
            expect(s, 11)
            Pb.write(s.outputStream, envelope(20, Pb().msg(1, hex).int(3, 1))) // options: we type the code (role INPUT)
            expect(s, 20)
            Pb.write(s.outputStream, envelope(30, Pb().msg(1, hex).int(2, 1))) // configuration
            expect(s, 31)
        }

        /** Pairing, part 2, with the code the TV shows. Returns false for a mistyped code (the TV keeps showing it). */
        fun finish(code: String): Boolean {
            val s = s ?: error("pairing not started")
            val secret = secret(clientKey().second, serverCert(s), code.trim().uppercase()) ?: return false
            runCatching { Pb.write(s.outputStream, envelope(40, Pb().bytes(1, secret))); expect(s, 41) }.onFailure { cancel(); throw it }
            prefs(c).edit().putString(host, fingerprint(serverCert(s))).apply()
            s.close()
            return true
        }

        fun cancel() { runCatching { s?.close() } }
    }

    /**
     * The pairing secret: SHA-256 of both RSA keys (modulus, exponent) and the last 4 code characters; the code's first
     * 2 characters are the hash's first byte, which catches a mistyped code before we send anything.
     */
    fun secret(client: X509Certificate, server: X509Certificate, code: String): ByteArray? {
        if (!code.matches(Regex("[0-9A-F]{6}"))) return null
        val a = client.publicKey as RSAPublicKey; val b = server.publicKey as RSAPublicKey
        val h = secret(a.modulus, a.publicExponent, b.modulus, b.publicExponent, code)
        return h.takeIf { (it[0].toInt() and 0xFF) == code.take(2).toInt(16) }
    }

    fun secret(cn: BigInteger, ce: BigInteger, sn: BigInteger, se: BigInteger, code: String): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            listOf(cn, ce, sn, se).forEach { update(unsigned(it)) }
            update(code.drop(2).chunked(2).map { it.toInt(16).toByte() }.toByteArray())
            digest()
        }

    // big-endian bytes without BigInteger's sign byte
    private fun unsigned(n: BigInteger) = n.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()

    /** A connection for key presses. Answers the TV's handshake and pings itself; [onClosed] when the TV drops it. */
    class Session(c: Context, private val host: String, private val onClosed: (Throwable?) -> Unit) {
        private val io = Executors.newSingleThreadExecutor()
        private val s: SSLSocket = connect(host, 6466).also { pinned(c, host, it) }
        private val ready = CountDownLatch(1) // the TV ignores keys until it has said "active"
        @Volatile var closed = false; private set

        init {
            io.execute { ready.await(3, TimeUnit.SECONDS) } // presses queue up behind the handshake
            Thread {
                val err = runCatching {
                    while (true) {
                        val m = Pb.read(s.inputStream) ?: break
                        when {
                            // which remote we are: these values are what the Google TV app's own protocol accepts
                            m.has(1) -> write(Pb().msg(1, Pb().int(1, FEATURES).msg(2, Pb().str(1, "Joint Remote").str(2, "mau").int(3, 1).str(4, "1").str(5, "atvremote").str(6, "1.0.0"))))
                            m.has(2) -> { write(Pb().msg(2, Pb().int(1, FEATURES))); ready.countDown() }
                            m.has(8) -> write(Pb().msg(9, Pb().int(1, m.msg(8)?.int(1) ?: 0)))
                        }
                    }
                }.exceptionOrNull()
                // dropped before it ever said "active": the TV no longer knows this phone, so pair again on the next press
                val refused = !closed && ready.count > 0L
                if (refused) prefs(c).edit().remove(host).apply()
                val ours = closed
                close(); if (!ours) onClosed(if (refused) Exception("the TV no longer knows this phone: press again to pair") else err ?: Exception("the TV ended it"))
            }.start()
        }

        private fun write(m: Pb) = synchronized(s) { Pb.write(s.outputStream, m) }
        private fun send(m: Pb) { if (!closed) runCatching { io.execute { runCatching { write(m) }.onFailure { close() } } } }

        /** A short press of an Android key code (KeyEvent.KEYCODE_*). */
        fun key(code: Int) = send(Pb().msg(10, Pb().int(1, code.toLong()).int(2, 3)))

        /** Opens a link on the TV (the app that handles it, or the browser). */
        fun open(url: String) = send(Pb().msg(90, Pb().str(1, url)))

        fun close() { closed = true; runCatching { s.close() }; io.shutdown() }
    }

    private const val FEATURES = 622L // ping, key, IME, power, volume, app link
}
