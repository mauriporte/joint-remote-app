package com.mau.remote

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Just enough protobuf for Google's TV remote messages (varints and nested messages), so we need no protobuf library. */
class Pb {
    private val out = ByteArrayOutputStream()
    fun int(field: Int, v: Long) = apply { varint(out, (field shl 3).toLong()); varint(out, v) }
    fun bytes(field: Int, v: ByteArray) = apply { varint(out, ((field shl 3) or 2).toLong()); varint(out, v.size.toLong()); out.write(v) }
    fun str(field: Int, v: String) = bytes(field, v.toByteArray())
    fun msg(field: Int, m: Pb) = bytes(field, m.toBytes())
    fun toBytes(): ByteArray = out.toByteArray()

    /** A received message: field number → its values (Long for varints, ByteArray for strings and nested messages). */
    class Read(b: ByteArray) {
        private val fields = HashMap<Int, MutableList<Any>>()
        init {
            val s = b.inputStream()
            while (s.available() > 0) {
                val tag = readVarint(s) ?: break
                val v: Any = when ((tag and 7).toInt()) {
                    0 -> readVarint(s) ?: break
                    2 -> ByteArray(readVarint(s)!!.toInt()).also { if (it.isNotEmpty() && s.read(it) != it.size) error("cut-off message") } // empty ones are common
                    5 -> s.skip(4)
                    1 -> s.skip(8)
                    else -> error("unsupported wire type")
                }
                fields.getOrPut((tag ushr 3).toInt()) { mutableListOf() } += v
            }
        }
        fun has(f: Int) = f in fields
        fun int(f: Int) = fields[f]?.firstOrNull() as? Long
        fun msg(f: Int) = (fields[f]?.firstOrNull() as? ByteArray)?.let(::Read)
        fun str(f: Int) = (fields[f]?.firstOrNull() as? ByteArray)?.decodeToString()
    }

    companion object {
        fun varint(o: OutputStream, v: Long) {
            var x = v
            while (x and 0x7FL.inv() != 0L) { o.write(((x and 0x7F) or 0x80).toInt()); x = x ushr 7 }
            o.write(x.toInt())
        }
        fun readVarint(s: InputStream): Long? {
            var r = 0L; var shift = 0
            while (true) {
                val b = s.read(); if (b < 0) return null
                r = r or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return r
                shift += 7
            }
        }
        /** The TV's framing: each message is preceded by its length as a varint. */
        fun write(o: OutputStream, m: Pb) { val b = m.toBytes(); val f = ByteArrayOutputStream(); varint(f, b.size.toLong()); f.write(b); o.write(f.toByteArray()); o.flush() }
        fun read(s: InputStream): Read? {
            val n = readVarint(s)?.toInt() ?: return null
            val b = ByteArray(n); var got = 0
            while (got < n) { val r = s.read(b, got, n - got); if (r < 0) return null; got += r }
            return Read(b)
        }
    }
}
