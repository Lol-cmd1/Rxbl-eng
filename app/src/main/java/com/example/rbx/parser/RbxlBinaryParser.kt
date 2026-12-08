package com.example.rbx.parser

import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxRay
import com.example.rbx.model.RbxRect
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
        "Bytecode", "ScriptBytecode", "Tags", "AttributesSerialize",
        "SmoothGrid", "MaterialColors", "PhysicsGrid", "VoxelGridAssetContentMap",
        "ValuesAndTimes", "MarkerValues", "CollisionGroupData"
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
        val sharedStringsByMd5 = HashMap<String, ByteArray>()
        val refBindings = mutableListOf<Triple<RbxInstance, String, Int>>()
        val metaEntries = HashMap<String, String>()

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
                    if (pBuf.remaining() >= 4) {
                        val count = pBuf.int.coerceIn(0, 256)
                        repeat(count) {
                            if (pBuf.remaining() >= 8) {
                                val k = readUtf8String(pBuf)
                                val v = readUtf8String(pBuf)
                                metaEntries[k] = v
                            }
                        }
                    }
                }
                "SSTR" -> {
                    if (pBuf.remaining() >= 8) {
                        pBuf.int // version
                        val count = pBuf.int
                        repeat(count) {
                            if (pBuf.remaining() >= 20) {
                                val md5Bytes = ByteArray(16)
                                pBuf.get(md5Bytes)
                                val md5Hex = md5Bytes.joinToString("") { "%02x".format(it) }
                                val raw = readRawBytes(pBuf)
                                val deduped = sharedStringsByMd5.getOrPut(md5Hex) { raw }
                                sharedStrings.add(deduped)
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
                        readPropertyArray(pBuf, propName, typeId, targets, sharedStrings, refBindings)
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

        // Resolve ALL binary Ref / Content-Object references generically (ObjectValue.Value, PrimaryPart, Welds, CameraSubject, etc.)
        for ((inst, propName, refId) in refBindings) {
            if (refId >= 0) {
                val target = instancesByRef[refId]
                if (target != null) {
                    inst.properties[propName] = target
                } else {
                    inst.properties.remove(propName)
                }
            } else {
                inst.properties.remove(propName)
            }
        }

        for (inst in instancesByRef.values) {
            if (inst.parent == null) root.addChild(inst)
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
        sharedStrings: List<ByteArray>,
        refBindings: MutableList<Triple<RbxInstance, String, Int>>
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
            0x08 -> { // Ray (6 IEEE754 floats per item)
                for (i in 0 until count) {
                    val ox = buf.float; val oy = buf.float; val oz = buf.float
                    val dx = buf.float; val dy = buf.float; val dz = buf.float
                    targets[i].properties[propName] = RbxRay(Vec3(ox, oy, oz), Vec3(dx, dy, dz))
                }
            }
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
            0x0F -> { // Vector2int16 (4 bytes per item)
                for (i in 0 until count) {
                    if (buf.remaining() < 4) break
                    val x = buf.short.toFloat()
                    val y = buf.short.toFloat()
                    targets[i].properties[propName] = Vec2(x, y)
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
                    refBindings.add(Triple(targets[i], propName, refs[i]))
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
            0x18 -> { // Rect
                val xMins = readInterleavedFloats(buf, count)
                val yMins = readInterleavedFloats(buf, count)
                val xMaxs = readInterleavedFloats(buf, count)
                val yMaxs = readInterleavedFloats(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = RbxRect(
                        Vec2(xMins[i], yMins[i]),
                        Vec2(xMaxs[i], yMaxs[i])
                    )
                }
            }
            0x19 -> { // PhysicalProperties (bit 0 = custom, bit 1 = AcousticAbsorption)
                for (i in 0 until count) {
                    if (!buf.hasRemaining()) break
                    val flags = buf.get().toInt() and 0xFF
                    if ((flags and 0x01) != 0) {
                        if (buf.remaining() < 20) break
                        val dens = buf.float
                        val fric = buf.float
                        val elast = buf.float
                        buf.float // frictionWeight
                        buf.float // elasticityWeight
                        if ((flags and 0x02) != 0 && buf.remaining() >= 4) {
                            targets[i].properties["AcousticAbsorption"] = buf.float
                        }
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
            0x1B -> { // Int64
                val vals = readInterleavedLongs(buf, count)
                for (i in 0 until count) {
                    targets[i].properties[propName] = unzig64(vals[i])
                }
            }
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
            0x1E -> { // OptionalCoordinateFrame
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
                // Studio writes a 0x02 Bool type marker byte before hasValue[count]
                if (buf.remaining() >= count + 1 && (buf.get(buf.position()).toInt() and 0xFF) == 0x02) {
                    buf.get()
                }
                val hasValue = ByteArray(count.coerceAtMost(buf.remaining()))
                buf.get(hasValue)
                for (i in hasValue.indices) {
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
            0x20 -> { // Font (Family, Weight, Style, CachedFaceId)
                for (i in 0 until count) {
                    val family = readUtf8String(buf)
                    val weight = if (buf.remaining() >= 2) buf.short.toInt() and 0xFFFF else 400
                    val style = if (buf.hasRemaining()) buf.get().toInt() and 0xFF else 0
                    val cachedFaceId = readUtf8String(buf)
                    targets[i].properties[propName] = mapOf(
                        "Family" to family,
                        "Weight" to weight,
                        "Style" to style,
                        "CachedFaceId" to cachedFaceId
                    )
                }
            }
            0x21 -> { // SecurityCapabilities (interleaved int64 array)
                if (buf.remaining() >= count * 8) {
                    val caps = readInterleavedLongs(buf, count)
                    for (i in 0 until count) {
                        targets[i].properties[propName] = caps[i]
                    }
                }
            }
            0x22 -> { // Content (SourceType + URIs + Object referents)
                val sourceTypes = readInterleavedInts(buf, count)
                val uriCount = buf.int.coerceIn(0, count * 2 + 16)
                val uris = ArrayList<String>(uriCount)
                repeat(uriCount) { uris.add(readUtf8String(buf)) }
                val objCount = buf.int.coerceIn(0, count * 2 + 16)
                val objRefs = if (objCount > 0) readDeltaReferents(buf, objCount) else IntArray(0)
                val extObjCount = if (buf.remaining() >= 4) buf.int.coerceIn(0, count * 2 + 16) else 0
                if (extObjCount > 0 && buf.remaining() >= extObjCount * 4) {
                    readDeltaReferents(buf, extObjCount)
                }
                var uriIdx = 0
                var objIdx = 0
                for (i in 0 until count) {
                    when (sourceTypes[i]) {
                        1 -> {
                            val u = uris.getOrElse(uriIdx++) { "" }
                            if (u.isNotEmpty()) targets[i].properties[propName] = u
                        }
                        2 -> {
                            val ref = objRefs.getOrElse(objIdx++) { -1 }
                            refBindings.add(Triple(targets[i], propName, ref))
                        }
                    }
                }
            }
            0x23 -> { // AssetContentMap / NetAssetRef
                if (buf.remaining() >= 4) {
                    val entries = buf.int.coerceIn(0, count * 8 + 64)
                    val resolved = HashMap<String, String>(entries)
                    repeat(entries) {
                        if (buf.remaining() < 8) return@repeat
                        val k = readUtf8String(buf)
                        val v = readUtf8String(buf)
                        if (k.isNotEmpty()) resolved[k] = v
                    }
                    if (resolved.isNotEmpty()) {
                        targets.firstOrNull()?.properties?.put(propName, resolved)
                    }
                }
                buf.position(buf.limit())
            }
        }
    }

    private fun readRawBytes(buf: ByteBuffer): ByteArray {
        if (buf.remaining() < 4) return ByteArray(0)
        val len = buf.int
        if (len <= 0) return ByteArray(0)
        val bytes = ByteArray(len.coerceAtMost(buf.remaining()))
        buf.get(bytes)
        return bytes
    }

    private fun readUtf8String(buf: ByteBuffer): String =
        String(readRawBytes(buf), StandardCharsets.UTF_8)

    private fun readInterleavedInts(buf: ByteBuffer, count: Int): IntArray {
        val needed = count * 4
        if (count <= 0 || buf.remaining() < needed) return IntArray(count.coerceAtLeast(0))
        val raw = ByteArray(needed)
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
        val out = FloatArray(count.coerceAtLeast(0))
        for (i in 0 until count) {
            val v = ints[i]
            val unrotated = (v ushr 1) or (v shl 31)
            out[i] = Float.fromBits(unrotated)
        }
        return out
    }

    private fun readDeltaReferents(buf: ByteBuffer, count: Int): IntArray {
        val raw = readInterleavedInts(buf, count)
        val out = IntArray(count.coerceAtLeast(0))
        var acc = 0
        for (i in 0 until count) {
            acc += unzig32(raw[i])
            out[i] = acc
        }
        return out
    }

    private fun readInterleavedLongs(buf: ByteBuffer, count: Int): LongArray {
        val needed = count * 8
        if (count <= 0 || buf.remaining() < needed) return LongArray(count.coerceAtLeast(0))
        val raw = ByteArray(needed)
        buf.get(raw)
        val out = LongArray(count)
        for (i in 0 until count) {
            var acc = 0L
            for (b in 0 until 8) {
                acc = (acc shl 8) or (raw[b * count + i].toLong() and 0xFFL)
            }
            out[i] = acc
        }
        return out
    }

    private fun unzig32(v: Int): Int = (v ushr 1) xor -(v and 1)
    private fun unzig64(v: Long): Long = (v ushr 1) xor -(v and 1L)
}
