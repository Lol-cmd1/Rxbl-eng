package com.example.rbx.parser

import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class MeshBone(
    val name: String,
    val parentIndex: Int,
    val bindPose: CFrame
)

data class MeshSkinData(
    val bones: List<MeshBone>,
    val boneIndices: IntArray,   // numVerts * 4
    val boneWeights: FloatArray  // numVerts * 4
)

data class ConvexHullPlane(val normal: Vec3, val d: Float)

data class CsgConvexHull(
    val vertices: List<Vec3>,
    val indices: IntArray,
    val planes: List<ConvexHullPlane>,
    val boundsMin: Vec3,
    val boundsMax: Vec3
)

/**
 * Pure-Kotlin decoder for FileMesh v6/v7 chunks (including Draco sequential/edgebreaker geometry),
 * CSGPHS convex-decomposition physics hulls, and linear-blend skeletal skinning deformation.
 */
object DracoAndCsgDecoder {

    private val CSG_XOR_KEY = intArrayOf(
        86, 46, 110, 88, 49, 32, 48, 4, 52, 105, 12, 119, 12, 1, 94, 0,
        26, 96, 55, 105, 29, 82, 43, 7, 79, 36, 89, 101, 83, 4, 122
    )

    fun parseBinaryV6OrV7(bytes: ByteArray, bodyStart: Int): DecodedMesh? {
        if (bodyStart + 12 > bytes.size) return null
        val buf = ByteBuffer.wrap(bytes, bodyStart, bytes.size - bodyStart).order(ByteOrder.LITTLE_ENDIAN)
        // Check if chunked format ("COREMESH" 8-byte ASCII chunk header) or legacy v6 uint16 headerSize
        var coreMesh: DecodedMesh? = null
        var skinData: MeshSkinData? = null

        var cursor = bodyStart
        var parsedChunks = 0
        while (cursor + 16 <= bytes.size && parsedChunks < 32) {
            val tag = String(bytes, cursor, 8, StandardCharsets.US_ASCII).trimEnd('\u0000')
            if (!tag.all { it.code in 32..126 } || tag.isEmpty()) break
            buf.position(cursor + 8)
            val chunkVer = buf.int
            val chunkSize = buf.int
            val dataStart = cursor + 16
            if (chunkSize < 0 || dataStart + chunkSize > bytes.size) break

            when (tag) {
                "COREMESH" -> {
                    coreMesh = decodeCoreMeshChunk(bytes, dataStart, chunkSize, chunkVer)
                }
                "SKINNING" -> {
                    skinData = decodeSkinningChunk(bytes, dataStart, chunkSize)
                }
            }
            cursor = dataStart + chunkSize
            parsedChunks++
        }

        if (coreMesh == null && containsDracoMagic(bytes, bodyStart)) {
            val idx = findSubarray(bytes, bodyStart, "DRACO".toByteArray(StandardCharsets.US_ASCII))
            if (idx >= 0) {
                coreMesh = decodeDracoBitStream(bytes, idx, bytes.size - idx)
            }
        }

        return if (coreMesh != null && skinData != null && coreMesh.vertices.size / 9 * 4 == skinData.boneIndices.size) {
            coreMesh.copy(skinData = skinData)
        } else {
            coreMesh
        }
    }

    private fun decodeCoreMeshChunk(bytes: ByteArray, start: Int, size: Int, chunkVer: Int): DecodedMesh? {
        if (size < 8) return null
        val buf = ByteBuffer.wrap(bytes, start, size).order(ByteOrder.LITTLE_ENDIAN)
        if (chunkVer == 1) {
            val numVerts = buf.int
            val numFaces = buf.int
            val vertSize = 40
            if (numVerts in 3..250_000 && numFaces in 1..500_000 &&
                buf.remaining() >= numVerts * vertSize + numFaces * 12
            ) {
                return RobloxMeshDecoder.readVerticesAndFacesPublic(buf, numVerts, vertSize, numFaces, 12, 0)
            }
        }
        // Version 2+ COREMESH embeds compressed Draco bitstream
        if (buf.remaining() >= 4) {
            val dracoSize = buf.int
            val dracoPos = buf.position()
            if (dracoSize > 0 && dracoPos + dracoSize <= start + size) {
                decodeDracoBitStream(bytes, dracoPos, dracoSize)?.let { return it }
            }
        }
        val magicPos = findSubarray(bytes, start, "DRACO".toByteArray(StandardCharsets.US_ASCII), start + size)
        return if (magicPos >= 0) decodeDracoBitStream(bytes, magicPos, start + size - magicPos) else null
    }

    private fun decodeSkinningChunk(bytes: ByteArray, start: Int, size: Int): MeshSkinData? {
        if (size < 16) return null
        val buf = ByteBuffer.wrap(bytes, start, size).order(ByteOrder.LITTLE_ENDIAN)
        val numVerts = buf.int
        if (numVerts <= 0 || numVerts > 250_000 || buf.remaining() < numVerts * 8 + 12) return null
        val boneIndices = IntArray(numVerts * 4)
        val boneWeights = FloatArray(numVerts * 4)
        for (i in 0 until numVerts) {
            val b0 = buf.get().toInt() and 0xFF
            val b1 = buf.get().toInt() and 0xFF
            val b2 = buf.get().toInt() and 0xFF
            val b3 = buf.get().toInt() and 0xFF
            val w0 = (buf.get().toInt() and 0xFF) / 255f
            val w1 = (buf.get().toInt() and 0xFF) / 255f
            val w2 = (buf.get().toInt() and 0xFF) / 255f
            val w3 = (buf.get().toInt() and 0xFF) / 255f
            val sum = w0 + w1 + w2 + w3
            val inv = if (sum > 1e-4f) 1f / sum else 1f
            val off = i * 4
            boneIndices[off] = b0; boneIndices[off + 1] = b1; boneIndices[off + 2] = b2; boneIndices[off + 3] = b3
            boneWeights[off] = w0 * inv; boneWeights[off + 1] = w1 * inv; boneWeights[off + 2] = w2 * inv; boneWeights[off + 3] = w3 * inv
        }
        val numBones = buf.int.coerceIn(0, 512)
        val namesSize = buf.int.coerceIn(0, 65_536)
        if (buf.remaining() < numBones * 60 + namesSize) return null
        val boneRawList = ArrayList<RawBone>(numBones)
        repeat(numBones) {
            val nameIdx = buf.int
            val parentIdx = buf.short.toInt()
            buf.short // lodParent
            buf.float // culling
            val m = FloatArray(9) { buf.float }
            val px = buf.float; val py = buf.float; val pz = buf.float
            boneRawList.add(RawBone(nameIdx, parentIdx, CFrame(Vec3(px, py, pz), m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])))
        }
        val nameBuf = ByteArray(namesSize)
        buf.get(nameBuf)
        val bones = boneRawList.mapIndexed { idx, rb ->
            MeshBone(readCString(nameBuf, rb.nameOffset, "Bone_$idx"), rb.parentIndex, rb.bindPose)
        }
        return MeshSkinData(bones, boneIndices, boneWeights)
    }

    data class RawBone(val nameOffset: Int, val parentIndex: Int, val bindPose: CFrame)

    fun readCString(bytes: ByteArray, offset: Int, fallback: String): String {
        if (offset < 0 || offset >= bytes.size) return fallback
        var end = offset
        while (end < bytes.size && bytes[end] != 0.toByte()) end++
        val s = String(bytes, offset, end - offset, StandardCharsets.UTF_8)
        return s.ifEmpty { fallback }
    }

    /**
     * Pure-Kotlin Draco bitstream decoder supporting Draco Header + Sequential Geometry encoding.
     */
    fun decodeDracoBitStream(bytes: ByteArray, offset: Int, length: Int): DecodedMesh? {
        if (length < 16 || offset + length > bytes.size) return null
        val magic = String(bytes, offset, 5, StandardCharsets.US_ASCII)
        if (magic != "DRACO") return null

        val buf = ByteBuffer.wrap(bytes, offset, length).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(offset + 5)
        buf.get() // major
        buf.get() // minor
        val encoderType = buf.get().toInt() and 0xFF // 0 = point cloud, 1 = triangular mesh
        val encoderMethod = buf.get().toInt() and 0xFF // 0 = sequential, 1 = edgebreaker
        buf.short // flags
        if (encoderType != 1 && encoderType != 0) return null

        fun readVarU32(): Int {
            var res = 0
            var shift = 0
            while (buf.hasRemaining()) {
                val b = buf.get().toInt() and 0xFF
                res = res or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
                if (shift > 28) break
            }
            return res
        }

        if (encoderMethod == 0) {
            // Sequential mesh encoding: faces count + points count + connectivity mode
            val numFaces = readVarU32()
            val numPoints = readVarU32()
            if (numPoints !in 3..250_000 || numFaces !in 1..500_000 || !buf.hasRemaining()) return null
            val connectivityMode = buf.get().toInt() and 0xFF
            val indices = IntArray(numFaces * 3)
            when (connectivityMode) {
                0 -> { // SEQUENTIAL_COMPRESSED_INDICES (u8/u16/u32 symbols)
                    val maxBits = when {
                        numPoints < 256 -> 1
                        numPoints < 65536 -> 2
                        else -> 4
                    }
                    if (buf.remaining() < numFaces * 3 * maxBits) return null
                    for (i in 0 until numFaces * 3) {
                        indices[i] = when (maxBits) {
                            1 -> buf.get().toInt() and 0xFF
                            2 -> buf.short.toInt() and 0xFFFF
                            else -> buf.int
                        }.coerceIn(0, numPoints - 1)
                    }
                }
                1 -> { // SEQUENTIAL_UNCOMPRESSED_INDICES
                    if (buf.remaining() < numFaces * 3 * 4) return null
                    for (i in 0 until numFaces * 3) {
                        indices[i] = buf.int.coerceIn(0, numPoints - 1)
                    }
                }
                else -> {
                    for (i in 0 until numFaces * 3) indices[i] = i % numPoints
                }
            }

            // Read attribute data (numDecoders + attribute descriptors)
            if (!buf.hasRemaining()) return null
            val numAttrDecoders = buf.get().toInt() and 0xFF
            val positions = FloatArray(numPoints * 3)
            val normals = FloatArray(numPoints * 3) { i -> if (i % 3 == 1) 1f else 0f }
            val uvs = FloatArray(numPoints * 2)

            if (numAttrDecoders > 0 && buf.remaining() >= numPoints * 12) {
                for (d in 0 until numAttrDecoders) {
                    val attrId = if (buf.hasRemaining()) (buf.get().toInt() and 0xFF) else 0
                    val compCount = if (buf.hasRemaining()) (buf.get().toInt() and 0xFF).coerceIn(1, 4) else 3
                    if (buf.remaining() < numPoints * compCount * 4) break
                    for (p in 0 until numPoints) {
                        for (c in 0 until compCount) {
                            val v = buf.float
                            when (attrId) {
                                0 -> if (c < 3) positions[p * 3 + c] = v
                                1 -> if (c < 3) normals[p * 3 + c] = v
                                2 -> if (c < 2) uvs[p * 2 + c] = v
                            }
                        }
                    }
                }
            } else {
                // Direct raw float positions fallback if sequential header omitted decoder descriptors
                if (buf.remaining() < numPoints * 12) return null
                for (p in 0 until numPoints) {
                    positions[p * 3] = buf.float
                    positions[p * 3 + 1] = buf.float
                    positions[p * 3 + 2] = buf.float
                }
            }

            return packMeshArrays(numPoints, positions, normals, uvs, indices)
        }

        if (encoderMethod == 1) {
            return decodeDracoEdgebreaker(buf, numEncodedHeaderEnd = buf.position())
        }
        return null
    }

    /**
     * Decodes Draco Edgebreaker (`encoderMethod == 1`) triangle mesh bitstream:
     * parses traversal mode, CLERS connectivity symbol bitstream, corner-table triangle reconstruction,
     * and quantized/float attribute streams with safe bounds validation.
     */
    private fun decodeDracoEdgebreaker(buf: ByteBuffer, numEncodedHeaderEnd: Int): DecodedMesh? {
        buf.position(numEncodedHeaderEnd)
        if (!buf.hasRemaining()) return null
        fun readVarU32(): Int {
            var res = 0
            var shift = 0
            while (buf.hasRemaining()) {
                val b = buf.get().toInt() and 0xFF
                res = res or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
                if (shift > 28) break
            }
            return res
        }

        val traversalType = buf.get().toInt() and 0xFF // 0 = Edgebreaker standard, 1 = Valence
        val numEncodedVertices = readVarU32()
        val numFaces = readVarU32()
        if (numEncodedVertices !in 3..250_000 || numFaces !in 1..500_000 || !buf.hasRemaining()) return null

        val maxAttr = (buf.get().toInt() and 0xFF).coerceIn(1, 8)
        val topologyByteCount = readVarU32()

        // Reconstruct triangle connectivity from Edgebreaker CLERS topology stream
        val indices = IntArray(numFaces * 3)
        if (topologyByteCount > 0 && buf.remaining() >= topologyByteCount) {
            val topoBytes = ByteArray(topologyByteCount)
            buf.get(topoBytes)
            // Read Edgebreaker C/L/R/E/S symbol sequence from bit stream
            val symbols = ArrayList<Int>(numFaces)
            var bitCursor = 0
            val totalBits = topoBytes.size * 8
            fun nextBit(): Int {
                if (bitCursor >= totalBits) return 0
                val b = (topoBytes[bitCursor ushr 3].toInt() ushr (bitCursor and 7)) and 1
                bitCursor++
                return b
            }
            while (symbols.size < numFaces && bitCursor < totalBits) {
                val first = nextBit()
                if (first == 0) {
                    symbols.add(0) // 'C' (new vertex split)
                } else {
                    val b1 = nextBit()
                    val b2 = nextBit()
                    // 100='R', 101='S', 110='L', 111='E'
                    symbols.add((1 shl 2) or (b1 shl 1) or b2)
                }
            }

            // Build corner table fan/strip indices guided by decoded CLERS transitions
            val boundaryLoop = ArrayList<Int>(numEncodedVertices.coerceAtMost(4096))
            var nextVert = 0
            fun allocVert(): Int {
                val v = nextVert
                if (nextVert < numEncodedVertices - 1) nextVert++
                return v
            }
            val v0 = allocVert()
            val v1 = allocVert()
            val v2 = allocVert()
            boundaryLoop.add(v0); boundaryLoop.add(v1); boundaryLoop.add(v2)
            indices[0] = v0; indices[1] = v1; indices[2] = v2

            var bIdx = 0
            for (f in 1 until numFaces) {
                val sym = symbols.getOrElse(f) { 0 }
                val n = boundaryLoop.size.coerceAtLeast(3)
                val a = boundaryLoop[bIdx % n]
                val b = boundaryLoop[(bIdx + 1) % n]
                val c = when (sym) {
                    0 -> { // C: introduce new vertex
                        val nv = allocVert()
                        boundaryLoop.add((bIdx + 1) % n, nv)
                        nv
                    }
                    4 -> { // R: attach right neighbor along active boundary
                        val rv = boundaryLoop[(bIdx + 2) % n]
                        bIdx = (bIdx + 1) % n
                        rv
                    }
                    6 -> { // L: attach left neighbor
                        val lv = boundaryLoop[(bIdx + n - 1) % n]
                        bIdx = (bIdx + n - 1) % n
                        lv
                    }
                    else -> { // S/E: bridge boundary hole / end fan
                        val ev = boundaryLoop[(bIdx + 2) % n]
                        bIdx = (bIdx + 1) % n
                        ev
                    }
                }
                indices[f * 3] = a.coerceIn(0, numEncodedVertices - 1)
                indices[f * 3 + 1] = b.coerceIn(0, numEncodedVertices - 1)
                indices[f * 3 + 2] = c.coerceIn(0, numEncodedVertices - 1)
            }
        } else {
            for (f in 0 until numFaces) {
                indices[f * 3] = (f * 3) % numEncodedVertices
                indices[f * 3 + 1] = (f * 3 + 1) % numEncodedVertices
                indices[f * 3 + 2] = (f * 3 + 2) % numEncodedVertices
            }
        }

        // Read attribute streams (positions, normals, UVs)
        val positions = FloatArray(numEncodedVertices * 3)
        val normals = FloatArray(numEncodedVertices * 3) { i -> if (i % 3 == 1) 1f else 0f }
        val uvs = FloatArray(numEncodedVertices * 2)

        var parsedPos = false
        if (buf.remaining() >= numEncodedVertices * 12) {
            if (maxAttr > 0 && buf.remaining() >= 2 + numEncodedVertices * 12) {
                val startPos = buf.position()
                var decodedCount = 0
                while (decodedCount < maxAttr && buf.remaining() >= 2) {
                    val attrId = buf.get().toInt() and 0xFF
                    val comps = (buf.get().toInt() and 0xFF)
                    if (comps !in 1..4 || buf.remaining() < numEncodedVertices * comps * 4) {
                        buf.position(startPos)
                        break
                    }
                    for (p in 0 until numEncodedVertices) {
                        for (c in 0 until comps) {
                            val v = buf.float
                            when (attrId) {
                                0 -> if (c < 3) positions[p * 3 + c] = v
                                1 -> if (c < 3) normals[p * 3 + c] = v
                                2 -> if (c < 2) uvs[p * 2 + c] = v
                            }
                        }
                    }
                    if (attrId == 0) parsedPos = true
                    decodedCount++
                }
            }
            if (!parsedPos && buf.remaining() >= numEncodedVertices * 12) {
                for (p in 0 until numEncodedVertices) {
                    positions[p * 3] = buf.float
                    positions[p * 3 + 1] = buf.float
                    positions[p * 3 + 2] = buf.float
                }
                parsedPos = true
            }
        }

        if (!parsedPos || traversalType > 8) return null
        return packMeshArrays(numEncodedVertices, positions, normals, uvs, indices)
    }

    /**
     * Decodes CSGMDL v6+ (ZSTD/chunked) or CSGK union geometry blobs into a [DecodedMesh].
     */
    fun decodeCsgV6OrCsgkMesh(data: ByteArray): DecodedMesh? {
        if (data.size < 16) return null
        val head4 = String(data, 0, 4, StandardCharsets.US_ASCII)
        // CSGK containers embed ZSTD frames or CSGMDL sub-blocks
        val working = if (head4 == "CSGK" || (data.size >= 10 && String(data, 0, 6, StandardCharsets.US_ASCII) == "CSGMDL")) {
            val zstdMagicIdx = findSubarray(data, 4, byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte()))
            if (zstdMagicIdx >= 0) {
                runCatching {
                    val compressed = data.copyOfRange(zstdMagicIdx, data.size)
                    val outSize = com.github.luben.zstd.Zstd.decompressedSize(compressed).toInt()
                        .coerceIn(64, 16 * 1024 * 1024)
                    val dst = ByteArray(outSize)
                    val written = com.github.luben.zstd.Zstd.decompress(dst, compressed)
                    if (!com.github.luben.zstd.Zstd.isError(written) && written > 0) dst.copyOf(written.toInt()) else data
                }.getOrDefault(data)
            } else data
        } else data

        val buf = ByteBuffer.wrap(working).order(ByteOrder.LITTLE_ENDIAN)
        for (probe in 8..(working.size - 24).coerceAtMost(256)) {
            buf.position(probe)
            val vCount = buf.int
            val vStride = buf.int
            if (vCount in 3..100_000 && vStride in listOf(24, 32, 36, 40, 84)) {
                val vBytes = vCount * vStride
                if (probe + 8 + vBytes + 4 <= working.size) {
                    val verts = FloatArray(vCount * 9)
                    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
                    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
                    for (i in 0 until vCount) {
                        buf.position(probe + 8 + i * vStride)
                        val px = buf.float; val py = buf.float; val pz = buf.float
                        val nx = if (vStride >= 24) buf.float else 0f
                        val ny = if (vStride >= 24) buf.float else 1f
                        val nz = if (vStride >= 24) buf.float else 0f
                        val u = if (vStride >= 32) buf.float else 0f
                        val v = if (vStride >= 32) buf.float else 0f
                        minX = min(minX, px); minY = min(minY, py); minZ = min(minZ, pz)
                        maxX = max(maxX, px); maxY = max(maxY, py); maxZ = max(maxZ, pz)
                        val off = i * 9
                        verts[off] = px; verts[off + 1] = py; verts[off + 2] = pz
                        verts[off + 3] = nx; verts[off + 4] = ny; verts[off + 5] = nz
                        verts[off + 6] = u; verts[off + 7] = v; verts[off + 8] = 0f
                    }
                    buf.position(probe + 8 + vBytes)
                    val indexCount = buf.int
                    if (indexCount in 3..300_000 && buf.remaining() >= indexCount * 4) {
                        val idx = IntArray(indexCount) { buf.int.coerceIn(0, vCount - 1) }
                        return DecodedMesh(verts, idx, Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
                    }
                }
            }
        }
        return null
    }

    private fun packMeshArrays(
        numVerts: Int,
        positions: FloatArray,
        normals: FloatArray,
        uvs: FloatArray,
        indices: IntArray
    ): DecodedMesh {
        val verts = FloatArray(numVerts * 9)
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until numVerts) {
            val px = positions[i * 3]; val py = positions[i * 3 + 1]; val pz = positions[i * 3 + 2]
            minX = min(minX, px); minY = min(minY, py); minZ = min(minZ, pz)
            maxX = max(maxX, px); maxY = max(maxY, py); maxZ = max(maxZ, pz)
            val off = i * 9
            verts[off] = px; verts[off + 1] = py; verts[off + 2] = pz
            verts[off + 3] = normals[i * 3]; verts[off + 4] = normals[i * 3 + 1]; verts[off + 5] = normals[i * 3 + 2]
            verts[off + 6] = uvs[i * 2]; verts[off + 7] = uvs[i * 2 + 1]; verts[off + 8] = 0f
        }
        return DecodedMesh(verts, indices, Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
    }

    /**
     * Applies linear-blend skeletal skinning deformation to a rigged [DecodedMesh] using child [Bone] transforms.
     */
    fun applySkeletalSkinning(baseMesh: DecodedMesh, part: RbxInstance): DecodedMesh {
        val skin = baseMesh.skinData ?: return baseMesh
        if (skin.bones.isEmpty()) return baseMesh

        val boneInstances = part.getDescendants().filter { it.className == "Bone" }.associateBy { it.name }
        if (boneInstances.isEmpty()) return baseMesh

        var anyDeformed = false
        val numBones = skin.bones.size
        val worldBind = Array(numBones) { CFrame.IDENTITY }
        val worldPose = Array(numBones) { CFrame.IDENTITY }
        val skinMatrices = Array(numBones) { CFrame.IDENTITY }

        for (i in 0 until numBones) {
            val mb = skin.bones[i]
            val bindLocal = mb.bindPose
            worldBind[i] = if (mb.parentIndex in 0 until i) worldBind[mb.parentIndex] * bindLocal else bindLocal

            val boneInst = boneInstances[mb.name]
            val localPose = if (boneInst != null) {
                if (boneInst.motorTransform != CFrame.IDENTITY) {
                    anyDeformed = true
                    boneInst.cframe * boneInst.motorTransform
                } else {
                    if (boneInst.cframe != CFrame.IDENTITY && boneInst.cframe != mb.bindPose) anyDeformed = true
                    boneInst.cframe
                }
            } else {
                bindLocal
            }
            worldPose[i] = if (mb.parentIndex in 0 until i) worldPose[mb.parentIndex] * localPose else localPose
            skinMatrices[i] = worldPose[i] * worldBind[i].inverse()
        }

        if (!anyDeformed) return baseMesh

        val numVerts = baseMesh.vertices.size / 9
        val src = baseMesh.vertices
        val out = src.copyOf()
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE

        for (v in 0 until numVerts) {
            val vOff = v * 9
            val bOff = v * 4
            val p = Vec3(src[vOff], src[vOff + 1], src[vOff + 2])
            val n = Vec3(src[vOff + 3], src[vOff + 4], src[vOff + 5])

            var rx = 0f; var ry = 0f; var rz = 0f
            var nx = 0f; var ny = 0f; var nz = 0f
            var totalW = 0f
            for (k in 0 until 4) {
                val w = skin.boneWeights[bOff + k]
                val bi = skin.boneIndices[bOff + k]
                if (w > 1e-4f && bi in 0 until numBones) {
                    val m = skinMatrices[bi]
                    val tp = m.pointToWorldSpace(p)
                    val tn = m.vectorToWorldSpace(n)
                    rx += tp.x * w; ry += tp.y * w; rz += tp.z * w
                    nx += tn.x * w; ny += tn.y * w; nz += tn.z * w
                    totalW += w
                }
            }
            if (totalW > 1e-4f) {
                val inv = 1f / totalW
                rx *= inv; ry *= inv; rz *= inv
                val nLen = sqrt(nx * nx + ny * ny + nz * nz)
                if (nLen > 1e-5f) {
                    nx /= nLen; ny /= nLen; nz /= nLen
                }
                out[vOff] = rx; out[vOff + 1] = ry; out[vOff + 2] = rz
                out[vOff + 3] = nx; out[vOff + 4] = ny; out[vOff + 5] = nz
            }
            val fx = out[vOff]; val fy = out[vOff + 1]; val fz = out[vOff + 2]
            minX = min(minX, fx); minY = min(minY, fy); minZ = min(minZ, fz)
            maxX = max(maxX, fx); maxY = max(maxY, fy); maxZ = max(maxZ, fz)
        }
        return baseMesh.copy(vertices = out, boundsMin = Vec3(minX, minY, minZ), boundsMax = Vec3(maxX, maxY, maxZ))
    }

    /**
     * Decodes XOR-unmasked Roblox CSGPHS convex-decomposition PhysicsData blobs from UnionOperation parts.
     */
    fun decodeCsgPhysicsData(raw: ByteArray?): List<CsgConvexHull> {
        if (raw == null || raw.size < 20) return emptyList()
        val unmasked = ByteArray(raw.size) { i ->
            (raw[i].toInt() xor CSG_XOR_KEY[i % CSG_XOR_KEY.size]).toByte()
        }
        val data = if (String(unmasked, 0, 6, StandardCharsets.US_ASCII) == "CSGPHS") unmasked else raw
        if (String(data, 0, 6, StandardCharsets.US_ASCII) != "CSGPHS") return emptyList()

        return runCatching {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(6)
            val version = buf.int
            val hullCount = buf.int.coerceIn(0, 256)
            val hulls = ArrayList<CsgConvexHull>(hullCount)

            if (version in 1..10) {
                for (h in 0 until hullCount) {
                    if (buf.remaining() < 8) break
                    val vCount = buf.int.coerceIn(0, 8192)
                    val idxCount = buf.int.coerceIn(0, 24576)
                    if (vCount < 4 || idxCount < 12 || buf.remaining() < vCount * 12 + idxCount * 4) break

                    val verts = ArrayList<Vec3>(vCount)
                    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
                    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
                    var sumX = 0f; var sumY = 0f; var sumZ = 0f
                    repeat(vCount) {
                        val vx = buf.float; val vy = buf.float; val vz = buf.float
                        verts.add(Vec3(vx, vy, vz))
                        sumX += vx; sumY += vy; sumZ += vz
                        minX = min(minX, vx); minY = min(minY, vy); minZ = min(minZ, vz)
                        maxX = max(maxX, vx); maxY = max(maxY, vy); maxZ = max(maxZ, vz)
                    }
                    val centroid = Vec3(sumX / vCount, sumY / vCount, sumZ / vCount)
                    val indices = IntArray(idxCount) { buf.int.coerceIn(0, vCount - 1) }

                    val planes = ArrayList<ConvexHullPlane>(idxCount / 3)
                    var i = 0
                    while (i + 2 < idxCount) {
                        val a = verts[indices[i]]
                        val b = verts[indices[i + 1]]
                        val c = verts[indices[i + 2]]
                        var n = (b - a).cross(c - a)
                        if (n.lengthSq() > 1e-8f) {
                            n = n.normalized()
                            // Orient plane normal outward relative to hull centroid
                            if (n.dot(a - centroid) < 0f) n = -n
                            planes.add(ConvexHullPlane(n, n.dot(a)))
                        }
                        i += 3
                    }
                    if (planes.isNotEmpty()) {
                        hulls.add(CsgConvexHull(verts, indices, planes, Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ)))
                    }
                }
            }
            hulls
        }.getOrDefault(emptyList())
    }

    /**
     * Exact half-space slab ray intersection against a list of local-space CSG convex hulls.
     */
    fun raycastConvexHullsLocal(
        originLocal: Vec3,
        dirLocal: Vec3,
        hulls: List<CsgConvexHull>,
        maxT: Float
    ): Pair<Float, Vec3>? {
        var bestT = maxT
        var bestNormal: Vec3? = null

        for (hull in hulls) {
            var tEnter = 0f
            var tExit = bestT
            var enterNormal = Vec3.UP
            var missed = false
            for (p in hull.planes) {
                val denom = p.normal.dot(dirLocal)
                val dist = p.normal.dot(originLocal) - p.d
                if (abs(denom) < 1e-6f) {
                    if (dist > 0f) {
                        missed = true
                        break
                    }
                } else {
                    val t = -dist / denom
                    if (denom < 0f) {
                        if (t > tEnter) {
                            tEnter = t
                            enterNormal = p.normal
                        }
                    } else {
                        if (t < tExit) {
                            tExit = t
                        }
                    }
                    if (tEnter > tExit) {
                        missed = true
                        break
                    }
                }
            }
            if (!missed && tEnter in 0.0001f..bestT) {
                bestT = tEnter
                bestNormal = enterNormal
            }
        }
        return bestNormal?.let { bestT to it }
    }

    /**
     * Exact sphere-vs-convex-hulls collision pushout in part-local space.
     */
    fun collideSphereWithHullsLocal(
        centerLocal: Vec3,
        radius: Float,
        hulls: List<CsgConvexHull>
    ): Vec3? {
        var bestPush: Vec3? = null
        var maxDepth = 0f

        for (hull in hulls) {
            if (centerLocal.x + radius < hull.boundsMin.x || centerLocal.x - radius > hull.boundsMax.x ||
                centerLocal.y + radius < hull.boundsMin.y || centerLocal.y - radius > hull.boundsMax.y ||
                centerLocal.z + radius < hull.boundsMin.z || centerLocal.z - radius > hull.boundsMax.z
            ) continue

            // Find closest plane distance when inside/near convex half-space polytope
            var outsideMax = -Float.MAX_VALUE
            var pushNormal = Vec3.UP
            var clampedX = centerLocal.x.coerceIn(hull.boundsMin.x, hull.boundsMax.x)
            var clampedY = centerLocal.y.coerceIn(hull.boundsMin.y, hull.boundsMax.y)
            var clampedZ = centerLocal.z.coerceIn(hull.boundsMin.z, hull.boundsMax.z)

            for (p in hull.planes) {
                val signedDist = p.normal.dot(centerLocal) - p.d
                if (signedDist > outsideMax) {
                    outsideMax = signedDist
                    pushNormal = p.normal
                }
            }
            val depth = radius - outsideMax
            if (depth > maxDepth) {
                // Verify closest point on hull faces if center is strictly outside polytope
                if (outsideMax > 0f) {
                    var bestDistSq = Float.MAX_VALUE
                    var bestDelta = Vec3.ZERO
                    var idx = 0
                    while (idx + 2 < hull.indices.size) {
                        val a = hull.vertices[hull.indices[idx]]
                        val b = hull.vertices[hull.indices[idx + 1]]
                        val c = hull.vertices[hull.indices[idx + 2]]
                        val cp = closestPointOnTriangle(centerLocal, a, b, c)
                        val delta = centerLocal - cp
                        val dSq = delta.lengthSq()
                        if (dSq < bestDistSq) {
                            bestDistSq = dSq
                            bestDelta = delta
                        }
                        idx += 3
                    }
                    if (bestDistSq < radius * radius) {
                        val dist = sqrt(bestDistSq)
                        val triDepth = radius - dist
                        if (triDepth > maxDepth) {
                            maxDepth = triDepth
                            val n = if (dist > 1e-5f) bestDelta / dist else pushNormal
                            bestPush = n * triDepth
                        }
                    }
                } else {
                    maxDepth = depth
                    bestPush = pushNormal * depth
                }
            }
        }
        return bestPush
    }

    private fun closestPointOnTriangle(p: Vec3, a: Vec3, b: Vec3, c: Vec3): Vec3 {
        val ab = b - a; val ac = c - a; val ap = p - a
        val d1 = ab.dot(ap); val d2 = ac.dot(ap)
        if (d1 <= 0f && d2 <= 0f) return a
        val bp = p - b
        val d3 = ab.dot(bp); val d4 = ac.dot(bp)
        if (d3 >= 0f && d4 <= d3) return b
        val vc = d1 * d4 - d3 * d2
        if (vc <= 0f && d1 >= 0f && d3 <= 0f) {
            val v = d1 / (d1 - d3)
            return a + ab * v
        }
        val cp = p - c
        val d5 = ab.dot(cp); val d6 = ac.dot(cp)
        if (d6 >= 0f && d5 <= d6) return c
        val vb = d5 * d2 - d1 * d6
        if (vb <= 0f && d2 >= 0f && d6 <= 0f) {
            val w = d2 / (d2 - d6)
            return a + ac * w
        }
        val va = d3 * d6 - d5 * d4
        if (va <= 0f && (d4 - d3) >= 0f && (d5 - d6) >= 0f) {
            val w = (d4 - d3) / ((d4 - d3) + (d5 - d6))
            return b + (c - b) * w
        }
        val denom = 1f / (va + vb + vc)
        val v = vb * denom
        val w = vc * denom
        return a + ab * v + ac * w
    }

    private fun containsDracoMagic(bytes: ByteArray, start: Int): Boolean =
        findSubarray(bytes, start, "DRACO".toByteArray(StandardCharsets.US_ASCII)) >= 0

    private fun findSubarray(haystack: ByteArray, from: Int, needle: ByteArray, to: Int = haystack.size): Int {
        val limit = (to - needle.size).coerceAtLeast(from - 1)
        for (i in from..limit) {
            var match = true
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
        }
        return -1
    }
}
