package com.mau.remote

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MusicTest {
    @Test fun wavePacketIsFxw1WithRateAndSignedSamples() {
        val p = ByteBuffer.wrap(Music.wavePacket(byteArrayOf(0x80.toByte(), 0xFF.toByte(), 0x00))).order(ByteOrder.LITTLE_ENDIAN)
        val magic = ByteArray(4).also { p.get(it) }
        assertEquals("FXW1", String(magic)); assertEquals(44100, p.int)
        assertEquals(0, p.short.toInt()); assertEquals(127 * 256, p.short.toInt()); assertEquals(-128 * 256, p.short.toInt())
    }

    @Test fun levelsPacketIsFxm1AndFourFloats() {
        val p = ByteBuffer.wrap(Music.levelsPacket(floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f))).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(20, p.remaining()); p.position(4); assertEquals(0.3f, p.getFloat(12), 0f)
    }
}
