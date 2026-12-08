package com.example.rbx.parser

import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.UDim
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import com.github.luben.zstd.Zstd
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Parser for Roblox Binary Place (.rbxl) and Binary Model (.rbxm) files.
 * Supports both LZ4 and ZSTD chunk compression, META, SSTR (raw ByteArray), INST, PROP, PRNT, and END.
 */
object RbxlBinaryParser {

    private val MAGIC = byteArrayOf(
        0x3C, 0x72, 0x6F, 0x62, 0x6C, 0x6F, 0x78, 0x21,
        0x89.toByte(), 0xFF.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00
    )

    private val BINARY_BLOB_PROPS = setOf(
        "MeshData", "MeshData2", "ChildData", "PhysicsData",
        "Bytecode", "ScriptBytecode", "Tags", "AttributesSerialize"
    )

    fun isBinaryRbxl(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC.size) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    data class ParseResult(
        val root: RbxInstance,
        val warnings: List<String>
    )

    fun parse(bytes: ByteArray): ParseResult {
        if (!isBinaryRbxl(bytes)) {
            throw IOException("Invalid .rbxl/.rbxm binary header")
        }

        val warnings = mutableListOf<String>()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(16)

        val version = buf.short.toInt() and 0xFFFF
        val classCount = buf.int
        val instanceCount = buf.int
        buf.long // reserved

        if (version != 0) {
            warnings.add("Unexpected binary format version: $version")
        }

        val root = RbxInstance("RBX_ROOT", "DataModel", "Game")
        val instancesByRef = HashMap<Int, RbxInstance>(instanceCount.coerceAtLeast(16))
        val instancesByClass = HashMap<Int, List<RbxInstance>>(classCount.coerceAtLeast(8))
        val sharedStrings = mutableListOf<ByteArray>()

        while (buf.remaining() >= 16) {
            val nameBytes = ByteArray(4)
            buf.get(nameBytes)
            val chunkName = String(nameBytes, StandardCharsets.US_ASCII)
            val compressedLen = buf.int
            val uncompressedLen = buf.int
            buf.int // reserved

            if (chunkName == "END\u0000") break

            val rawLen = if (compressedLen == 0) uncompressedLen else compressedLen
            if (rawLen < 0 || rawLen > buf.remaining()) {
                warnings.add("Truncated chunk '$chunkName' ($rawLen bytes)")
                break
            }

            val chunkBytes = ByteArray(rawLen)
            buf.get(chunkBytes)

            val payload: ByteArray = if (compressedLen == 0) {
                chunkBytes
            } else if (isZstdFrame(chunkBytes)) {
                try {
                    decompressZstd(chunkBytes, uncompressedLen)
                } catch (t: Throwable) {
                    warnings.add("ZSTD decompression error in '$chunkName': ${t.message}")
                    continue
                }
            } else {
                try {
                    Lz4BlockDecoder.decompress(chunkBytes, uncompressedLen)
                } catch (e: Exception) {
                    warnings.add("LZ4 decompression error in '$chunkName': ${e.message}")
                    continue
                }
            }

            val pBuf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
            when (chunkName) {
                "META" -> {
                    // Metadata key-value pairs
                }
                "SSTR" -> {
                    if (pBuf.remaining() >= 8) {
                        pBuf.int // version
                        val count = pBuf.int
                        repeat(count) {
                            if (pBuf.remaining() >= 20) {
                                pBuf.position(pBuf.position() + 16) // MD5
                                sharedStrings.add(readRawBytes(pBuf))
                            }
                        }
                    }
                }
                "INST" -> {
                    val classIndex = pBuf.int
                    val className = readUtf8String(pBuf)
                    val objectFormat = pBuf.get().toInt() and 0xFF
                    val count = pBuf.int
                    val refs = readDeltaReferents(pBuf, count)
                    if (objectFormat == 1 && pBuf.remaining() >= count) {
                        pBuf.position(pBuf.position() + count)
                    }
                    val list = ArrayList<RbxInstance>(count)
                    for (r in refs) {
                        val inst = RbxInstance(r.toString(), className, className)
                        instancesByRef[r] = inst
                        list.add(inst)
                    }
                    instancesByClass[classIndex] = list
                }
                "PROP" -> {
                    val classIndex = pBuf.int
                    val propName = readUtf8String(pBuf)
                    val typeId = pBuf.get().toInt() and 0xFF
                    val targets = instancesByClass[classIndex] ?: continue
                    try {
                        readPropertyArray(pBuf, propName, typeId, targets, sharedStrings)
                    } catch (e: Exception) {
                        warnings.add("Skipped PROP $propName (type=0x${typeId.toString(16)}): ${e.message}")
                    }
                }
                "PRNT" -> {
                    pBuf.get() // version
                    val count = pBuf.int
                    val children = readDeltaReferents(pBuf, count)
                    val parents = readDeltaReferents(pBuf, count)
                    for (i in 0 until count) {
                        val child = instancesByRef[children[i]] ?: continue
                        val parentId = parents[i]
                        if (parentId == -1) {
                            root.addChild(child)
                        } else {
                            val parent = instancesByRef[parentId]
                            if (parent != null) parent.addChild(child) else root.addChild(child)
                        }
                    }
                }
            }
        }

        for (inst in instancesByRef.values) {
            if (inst.parent == null) root.addChild(inst)
            for (refProp in arrayOf("Adornee", "PrimaryPart", "Part0", "Part1", "Attachment0", "Attachment1")) {
                val refId = inst.properties[refProp] as? Int
                if (refId != null && refId >= 0) {
                    instancesByRef[refId]?.let { inst.properties[refProp] = it }
                }
            }
            inst.finalizeProperties()
        }

        return ParseResult(root, warnings)
    }

    private fun isZstdFrame(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            (bytes[0].toInt() and 0xFF) == 0x28 &&
            (bytes[1].toInt() and 0xFF) == 0xB5 &&
            (bytes[2].toInt() and 0xFF) == 0x2F &&
            (bytes[3].toInt() and 0xFF) == 0xFD

    private fun decompressZstd(src: ByteArray, uncompressedLen: Int): ByteArray {
        val dst = ByteArray(uncompressedLen)
        val written = Zstd.decompress(dst, src)
        if (Zstd.isError(written)) {
            throw IOException(Zstd.getErrorName(written))
        }
        return dst
    }

    private fun readPropertyArray(
        buf: ByteBuffer,
        propName: String,
        typeId: Int,
        targets: List<RbxInstance>,
        sharedStrings: List<ByteArray>
    ) {
        val count = targets.size
        if (count == 0) return

        when (typeId) {
            0x01, 0x1D -> { // String / Bytecode / BinaryString
                val keepBinary = propName in BINARY_BLOB_PROPS
                for (i in 0 until count) {
                    val raw = readRawBytes(buf)
                    targets[i].properties[propName] = if (keepBinary) raw else String(raw, StandardCharsets.UTF_8)
                }
            }
            0x02 -> {
                for (i in 0 until count) {
                    targets[i].properties[propName] = (buf.get().toInt() != 0)
                }
            }
            0x03 -> {
                val vals = readInterleavedInts(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = unzig32(vals[i])
                }
            }
            0x04 -> {
                val vals = readInterleavedFloats(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = vals[i]
                }
            }
            0x05 -> {
                for (i in 0 until count) {
                    targets[i].properties[propName] = buf.double
                }
            }
            0x06 -> {
                val scales = readInterleavedFloats(buf, count)
                val offsets = readInterleavedInts(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = UDim(scales[i], unzig32(offsets[i]))
                }
            }
            0x07 -> {
                val xScales = readInterleavedFloats(buf, count)
                val yScales = readInterleavedFloats(buf, count)
                val xOffsets = readInterleavedInts(buf, count)
                val yOffsets = readInterleavedInts(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = UDim2(
                        xScale = xScales[i],
                        xOffset = unzig32(xOffsets[i]),
                        yScale = yScales[i],
                        yOffset = unzig32(yOffsets[i])
                    )
                }
            }
            0x08 -> buf.position(buf.position() + count * 24)
            0x09, 0x0A -> buf.position(buf.position() + count)
            0x0B -> {
                val vals = readInterleavedInts(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = vals[i]
                }
            }
            0x0C -> {
                val rs = readInterleavedFloats(buf, count)
                val gs = readInterleavedFloats(buf, count)
                val bs = readInterleavedFloats(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = Color3(rs[i], gs[i], bs[i])
                }
            }
            0x0D -> {
                val xs = readInterleavedFloats(buf, count)
                val ys = readInterleavedFloats(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = Vec2(xs[i], ys[i])
                }
            }
            0x0E -> {
                val xs = readInterleavedFloats(buf, count)
                val ys = readInterleavedFloats(buf, count)
                val zs = readInterleavedFloats(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = Vec3(xs[i], ys[i], zs[i])
                }
            }
            0x10 -> {
                val rotations = ArrayList<FloatArray?>(count)
                val orientIds = IntArray(count)
                for (i in 0 until count) {
                    val oid = buf.get().toInt() and 0xFF
                    orientIds[i] = oid
                    if (oid == 0) {
                        val m = FloatArray(9)
                        for (j in 0 until 9) m[j] = buf.float
                        rotations.add(m)
                    } else {
                        rotations.add(null)
                    }
                }
                val xs = readInterleavedFloats(buf, count)
                val ys = readInterleavedFloats(buf, count)
                val zs = readInterleavedFloats(buf, count)
                for (i in 0 until count) {
                    val pos = Vec3(xs[i], ys[i], zs[i])
                    val cf = if (orientIds[i] > 0) {
                        CFrame.fromBinaryRotationId(orientIds[i], pos)
                    } else {
                        val m = rotations[i]!!
                        CFrame(pos, m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])
                    }
                    targets[i].properties[propName] = cf
                }
            }
            0x12 -> {
                val vals = readInterleavedInts(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = vals[i]
                }
            }
            0x13 -> {
                val refs = readDeltaReferents(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = refs[i]
                }
            }
            0x14 -> buf.position(buf.position() + count * 6)
            0x15 -> { // NumberSequence
                for (i in 0 until count) {
                    val kCount = buf.int.coerceIn(0, 256)
                    val kps = ArrayList<com.example.rbx.model.NumberSequenceKeypoint>(kCount)
                    repeat(kCount) {
                        val t = buf.float
                        val v = buf.float
                        val e = buf.float
                        kps.add(com.example.rbx.model.NumberSequenceKeypoint(t, v, e))
                    }
                    if (kps.isNotEmpty()) {
                        targets[i].properties[propName] = com.example.rbx.model.NumberSequence(kps)
                    }
                }
            }
            0x16 -> { // ColorSequence
                for (i in 0 until count) {
                    val kCount = buf.int.coerceIn(0, 256)
                    val kps = ArrayList<com.example.rbx.model.ColorSequenceKeypoint>(kCount)
                    repeat(kCount) {
                        val t = buf.float
                        val r = buf.float
                        val g = buf.float
                        val b = buf.float
                        buf.float // envelope
                        kps.add(com.example.rbx.model.ColorSequenceKeypoint(t, Color3(r, g, b)))
                    }
                    if (kps.isNotEmpty()) {
                        targets[i].properties[propName] = com.example.rbx.model.ColorSequence(kps)
                    }
                }
            }
            0x17 -> { // NumberRange
                for (i in 0 until count) {
                    val min = buf.float
                    val max = buf.float
                    targets[i].properties[propName] = com.example.rbx.model.NumberRange(min, max)
                }
            }
            0x18 -> repeat(4) { readInterleavedFloats(buf, count) }
            0x19 -> {
                for (i in 0 until count) {
                    val custom = buf.get().toInt()
                    if (custom != 0) {
                        val dens = buf.float
                        val fric = buf.float
                        val elast = buf.float
                        buf.float // frictionWeight
                        buf.float // elasticityWeight
                        targets[i].properties["Density"] = dens
                        targets[i].properties["Friction"] = fric
                        targets[i].properties["Elasticity"] = elast
                    }
                }
            }
            0x1A -> {
                val rs = ByteArray(count)
                val gs = ByteArray(count)
                val bs = ByteArray(count)
                buf.get(rs); buf.get(gs); buf.get(bs)
                for (i in 0 until count) {
                    targets[i].properties[propName] = Color3.fromRgb(
                        rs[i].toInt() and 0xFF,
                        gs[i].toInt() and 0xFF,
                        bs[i].toInt() and 0xFF
                    )
                }
            }
            0x1B -> buf.position(buf.position() + count * 8)
            0x1C -> { // SharedString -> preserve raw ByteArray!
                val idxs = readInterleavedInts(buf, count)
                val keepBinary = propName in BINARY_BLOB_PROPS
                for (i in 0 until count) {
                    val idx = idxs[i]
                    if (idx in sharedStrings.indices) {
                        val raw = sharedStrings[idx]
                        targets[i].properties[propName] = if (keepBinary) raw else String(raw, StandardCharsets.UTF_8)
                    }
                }
            }
            0x1E -> {
                val rotations = ArrayList<FloatArray?>(count)
                val orientIds = IntArray(count)
                for (i in 0 until count) {
                    val oid = buf.get().toInt() and 0xFF
                    orientIds[i] = oid
                    if (oid == 0) {
                        val m = FloatArray(9)
                        for (j in 0 until 9) m[j] = buf.float
                        rotations.add(m)
                    } else {
                        rotations.add(null)
                    }
                }
                val xs = readInterleavedFloats(buf, count)
                val ys = readInterleavedFloats(buf, count)
                val zs = readInterleavedFloats(buf, count)
                val hasValue = ByteArray(count)
                buf.get(hasValue)
                for (i in 0 until count) {
                    if (hasValue[i].toInt() != 0) {
                        val pos = Vec3(xs[i], ys[i], zs[i])
                        val cf = if (orientIds[i] > 0) {
                            CFrame.fromBinaryRotationId(orientIds[i], pos)
                        } else {
                            val m = rotations[i]!!
                            CFrame(pos, m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])
                        }
                        targets[i].properties[propName] = cf
                    }
                }
            }
            0x1F -> buf.position(buf.position() + count * 16)
            0x20 -> {
                for (i in 0 until count) {
                    readRawBytes(buf); buf.short; buf.get(); readRawBytes(buf)
                }
            }
        }
    }

    private fun readRawBytes(buf: ByteBuffer): ByteArray {
        val len = buf.int
        if (len <= 0) return ByteArray(0)
        val bytes = ByteArray(len.coerceAtMost(buf.remaining()))
        buf.get(bytes)
        return bytes
    }

    private fun readUtf8String(buf: ByteBuffer): String =
        String(readRawBytes(buf), StandardCharsets.UTF_8)

    private fun readInterleavedInts(buf: ByteBuffer, count: Int): IntArray {
        val raw = ByteArray(count * 4)
        buf.get(raw)
        val out = IntArray(count)
        for (i in 0 until count) {
            val b0 = raw[i].toInt() and 0xFF
            val b1 = raw[count + i].toInt() and 0xFF
            val b2 = raw[count * 2 + i].toInt() and 0xFF
            val b3 = raw[count * 3 + i].toInt() and 0xFF
            out[i] = (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }
        return out
    }

    private fun readInterleavedFloats(buf: ByteBuffer, count: Int): FloatArray {
        val ints = readInterleavedInts(buf, count)
        val out = FloatArray(count)
        for (i in 0 until count) {
            val v = ints[i]
            val unrotated = (v ushr 1) or (v shl 31)
            out[i] = Float.fromBits(unrotated)
        }
        return out
    }

    private fun readDeltaReferents(buf: ByteBuffer, count: Int): IntArray {
        val raw = readInterleavedInts(buf, count)
        val out = IntArray(count)
        var acc = 0
        for (i in 0 until count) {
            acc += unzig32(raw[i])
            out[i] = acc
        }
        return out
    }

    private fun unzig32(v: Int): Int = (v ushr 1) xor -(v and 1)
}
