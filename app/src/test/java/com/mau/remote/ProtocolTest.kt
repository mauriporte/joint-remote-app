package com.mau.remote

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.math.BigInteger

class ProtocolTest {
    @Test fun keyPressEncodesLikeProtobuf() {
        // RemoteMessage { remote_key_inject (10) { key_code: 19 (DPAD_UP), direction: 3 (SHORT) } }
        val b = Pb().msg(10, Pb().int(1, 19).int(2, 3)).toBytes()
        assertArrayEquals(byteArrayOf(0x52, 4, 0x08, 19, 0x10, 3), b)
    }

    @Test fun framedMessagesRoundTrip() {
        val out = ByteArrayOutputStream()
        Pb.write(out, Pb().int(1, 2).int(2, 200).msg(11, Pb().str(1, "LivingRoomTV")))
        Pb.write(out, Pb().int(8, 300_000))
        val input = out.toByteArray().inputStream()
        val a = Pb.read(input)!!
        assertEquals(200L, a.int(2)); assertEquals("LivingRoomTV", a.msg(11)!!.str(1))
        assertEquals(300_000L, Pb.read(input)!!.int(8))
        assertNull(Pb.read(input))
    }

    @Test fun readsTheTvsPairingAck() {
        // what a Google TV answers to a pairing request: version 2, status 200, an empty PairingRequestAck (field 11) at the end
        val ack = Pb.read(byteArrayOf(7, 0x08, 0x02, 0x10, 0xC8.toByte(), 0x01, 0x5A, 0x00).inputStream())!!
        assertEquals(200L, ack.int(2)); assertTrue(ack.has(11))
    }

    @Test fun pairingSecretChecksTheCodesFirstByte() {
        val n = BigInteger("C0FFEE".repeat(40), 16); val e = BigInteger.valueOf(65537)
        val h = Atv.secret(n, e, n.add(BigInteger.ONE), e, "00ABCD")
        val code = "%02X".format(h[0]) + "ABCD" // what the TV would show
        assertArrayEquals(h, Atv.secret(n, e, n.add(BigInteger.ONE), e, code)) // first byte doesn't enter the hash
        assertTrue(code.matches(Regex("[0-9A-F]{6}")))
    }

    @Test fun signedRequestsVerifyOnceAndOnlyUnchanged() {
        val secret = Auth.random(32); val now = 1_000_000L
        val sig = Auth.sign(secret, "POST", "/cmd", now, "nonce-123", """{"type":"key"}""")
        val v = Auth.Verifier()
        assertFalse(v.ok(secret, "POST", "/cmd", now, "nonce-123", """{"type":"text"}""", sig, now)) // body changed
        assertFalse(v.ok(Auth.random(32), "POST", "/cmd", now, "nonce-123", """{"type":"key"}""", sig, now)) // other secret
        assertFalse(v.ok(secret, "POST", "/cmd", now, "nonce-123", """{"type":"key"}""", sig, now + Auth.SKEW_MS + 1)) // stale
        assertTrue(v.ok(secret, "POST", "/cmd", now, "nonce-123", """{"type":"key"}""", sig, now))
        assertFalse(v.ok(secret, "POST", "/cmd", now, "nonce-123", """{"type":"key"}""", sig, now)) // replayed
    }
}
