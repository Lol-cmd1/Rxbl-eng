package com.example.rbx.engine

import com.example.rbx.model.BrickColors
import com.example.rbx.model.Color3
import com.example.rbx.model.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * First-class Roblox BrickColor datatype wrapper preserving ID, Name, and RGB Color3.
 */
data class RbxBrickColor(
    val id: Int,
    val name: String,
    val color: Color3
) {
    override fun equals(other: Any?): Boolean = other is RbxBrickColor && other.id == id
    override fun hashCode(): Int = id
    override fun toString(): String = name

    companion object {
        fun fromId(id: Int): RbxBrickColor {
            val e = BrickColors.entryFromId(id)
            return RbxBrickColor(e.id, e.name, e.color)
        }

        fun fromName(name: String): RbxBrickColor {
            val e = BrickColors.entryFromName(name)
            return RbxBrickColor(e.id, e.name, e.color)
        }

        fun fromColor3(c: Color3): RbxBrickColor {
            val e = BrickColors.closestTo(c)
            return RbxBrickColor(e.id, e.name, e.color)
        }

        fun fromAny(v: Any?): RbxBrickColor = when (v) {
            is RbxBrickColor -> v
            is Number -> fromId(v.toInt())
            is String -> fromName(v)
            is Color3 -> fromColor3(v)
            else -> fromId(194)
        }
    }
}

/**
 * Luau `buffer` userdata supporting little-endian binary reads/writes and bitfield operations.
 */
class LuauBuffer(val data: ByteArray) {
    val size: Int get() = data.size

    private fun checkBounds(offset: Int, byteCount: Int) {
        if (offset < 0 || byteCount < 0 || offset + byteCount > data.size) {
            throw IndexOutOfBoundsException("buffer access out of bounds (offset=$offset, len=$byteCount, size=${data.size})")
        }
    }

    fun readI8(offset: Int): Int {
        checkBounds(offset, 1)
        return data[offset].toInt()
    }

    fun readU8(offset: Int): Int {
        checkBounds(offset, 1)
        return data[offset].toInt() and 0xFF
    }

    fun readI16(offset: Int): Int {
        checkBounds(offset, 2)
        return ByteBuffer.wrap(data, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
    }

    fun readU16(offset: Int): Int {
        checkBounds(offset, 2)
        return ByteBuffer.wrap(data, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
    }

    fun readI32(offset: Int): Int {
        checkBounds(offset, 4)
        return ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
    }

    fun readU32(offset: Int): Long {
        checkBounds(offset, 4)
        return ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    fun readF32(offset: Int): Double {
        checkBounds(offset, 4)
        return ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).float.toDouble()
    }

    fun readF64(offset: Int): Double {
        checkBounds(offset, 8)
        return ByteBuffer.wrap(data, offset, 8).order(ByteOrder.LITTLE_ENDIAN).double
    }

    fun readString(offset: Int, count: Int): String {
        checkBounds(offset, count)
        return String(data, offset, count, Charsets.ISO_8859_1)
    }

    fun writeI8(offset: Int, v: Int) {
        checkBounds(offset, 1)
        data[offset] = v.toByte()
    }

    fun writeU8(offset: Int, v: Int) {
        checkBounds(offset, 1)
        data[offset] = (v and 0xFF).toByte()
    }

    fun writeI16(offset: Int, v: Int) {
        checkBounds(offset, 2)
        ByteBuffer.wrap(data, offset, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort())
    }

    fun writeU16(offset: Int, v: Int) {
        checkBounds(offset, 2)
        ByteBuffer.wrap(data, offset, 2).order(ByteOrder.LITTLE_ENDIAN).putShort((v and 0xFFFF).toShort())
    }

    fun writeI32(offset: Int, v: Int) {
        checkBounds(offset, 4)
        ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(v)
    }

    fun writeU32(offset: Int, v: Long) {
        checkBounds(offset, 4)
        ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putInt((v and 0xFFFFFFFFL).toInt())
    }

    fun writeF32(offset: Int, v: Float) {
        checkBounds(offset, 4)
        ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v)
    }

    fun writeF64(offset: Int, v: Double) {
        checkBounds(offset, 8)
        ByteBuffer.wrap(data, offset, 8).order(ByteOrder.LITTLE_ENDIAN).putDouble(v)
    }

    fun writeString(offset: Int, value: String, count: Int?) {
        val raw = value.toByteArray(Charsets.ISO_8859_1)
        val n = (count ?: raw.size).coerceIn(0, raw.size)
        checkBounds(offset, n)
        System.arraycopy(raw, 0, data, offset, n)
    }

    fun fill(offset: Int, count: Int, value: Int) {
        checkBounds(offset, count)
        java.util.Arrays.fill(data, offset, offset + count, (value and 0xFF).toByte())
    }

    fun copyTo(targetOffset: Int, source: LuauBuffer, sourceOffset: Int, count: Int) {
        source.checkBounds(sourceOffset, count)
        checkBounds(targetOffset, count)
        System.arraycopy(source.data, sourceOffset, data, targetOffset, count)
    }

    fun readBits(bitOffset: Int, bitCount: Int): Long {
        if (bitOffset < 0 || bitCount !in 0..32 || bitOffset + bitCount > data.size * 8) {
            throw IndexOutOfBoundsException("buffer bit access out of bounds")
        }
        var acc = 0L
        for (i in 0 until bitCount) {
            val totalBit = bitOffset + i
            val byteIdx = totalBit ushr 3
            val bitIdx = totalBit and 7
            val bit = (data[byteIdx].toInt() ushr bitIdx) and 1
            acc = acc or (bit.toLong() shl i)
        }
        return acc
    }

    fun writeBits(bitOffset: Int, bitCount: Int, value: Long) {
        if (bitOffset < 0 || bitCount !in 0..32 || bitOffset + bitCount > data.size * 8) {
            throw IndexOutOfBoundsException("buffer bit access out of bounds")
        }
        for (i in 0 until bitCount) {
            val totalBit = bitOffset + i
            val byteIdx = totalBit ushr 3
            val bitIdx = totalBit and 7
            val mask = 1 shl bitIdx
            val bitSet = ((value ushr i) and 1L) != 0L
            data[byteIdx] = if (bitSet) {
                (data[byteIdx].toInt() or mask).toByte()
            } else {
                (data[byteIdx].toInt() and mask.inv()).toByte()
            }
        }
    }

    companion object {
        fun create(size: Int): LuauBuffer = LuauBuffer(ByteArray(size.coerceIn(0, 64 * 1024 * 1024)))
        fun fromString(s: String): LuauBuffer = LuauBuffer(s.toByteArray(Charsets.ISO_8859_1))
    }
}

/**
 * Seeded Roblox `Random.new(seed)` PRNG datatype.
 */
class LuauRandom(seed: Long? = null) {
    private val initialSeed: Long = seed ?: System.nanoTime()
    private val rng = java.util.Random(initialSeed)

    fun nextNumber(min: Double = 0.0, max: Double = 1.0): Double {
        return min + rng.nextDouble() * (max - min)
    }

    fun nextInteger(min: Int, max: Int): Int {
        val lo = kotlin.math.min(min, max)
        val hi = kotlin.math.max(min, max)
        val span = hi.toLong() - lo.toLong() + 1L
        return if (span <= 0L || span > Int.MAX_VALUE) {
            lo + ((rng.nextDouble() * span.coerceAtLeast(1L)).toInt())
        } else {
            lo + rng.nextInt(span.toInt())
        }
    }

    fun nextUnitVector(): Vec3 {
        val z = rng.nextDouble() * 2.0 - 1.0
        val theta = rng.nextDouble() * (2.0 * Math.PI)
        val r = sqrt((1.0 - z * z).coerceAtLeast(0.0))
        return Vec3((r * cos(theta)).toFloat(), (r * sin(theta)).toFloat(), z.toFloat())
    }

    fun shuffle(tbl: MutableMap<Any?, Any?>) {
        var n = 1
        while (tbl.containsKey(n.toDouble()) && tbl[n.toDouble()] != null) n++
        val len = n - 1
        for (i in len downTo 2) {
            val j = rng.nextInt(i) + 1
            val ki = i.toDouble()
            val kj = j.toDouble()
            val tmp = tbl[ki]
            tbl[ki] = tbl[kj]
            tbl[kj] = tmp
        }
    }

    fun clone(): LuauRandom = LuauRandom(initialSeed)
}
