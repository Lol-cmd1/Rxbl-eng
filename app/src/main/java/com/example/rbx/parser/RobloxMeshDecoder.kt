package com.example.rbx.parser

import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.min

/**
 * Decoded 3D triangle mesh ready for OpenGL ES 3.0 VAO/VBO/IBO upload.
 * Vertex stride: 9 floats -> pos(3), normal(3), uv(2), faceFlag(1).
 */
data class DecodedMesh(
    val vertices: FloatArray,
    val indices: IntArray,
    val boundsMin: Vec3,
    val boundsMax: Vec3
) {
    val boundsSize: Vec3
        get() = Vec3(
            (boundsMax.x - boundsMin.x).coerceAtLeast(0.001f),
            (boundsMax.y - boundsMin.y).coerceAtLeast(0.001f),
            (boundsMax.z - boundsMin.z).coerceAtLeast(0.001f)
        )

    val boundsCenter: Vec3
        get() = (boundsMin + boundsMax) * 0.5f
}

/**
 * Decodes Roblox FileMesh (.mesh v1.00-v5.00) and UnionOperation CSGMDL blobs + ChildData fallback.
 */
object RobloxMeshDecoder {

    private val CSG_XOR_KEY = intArrayOf(
        86, 46, 110, 88, 49, 32, 48, 4, 52, 105, 12, 119, 12, 1, 94, 0,
        26, 96, 55, 105, 29, 82, 43, 7, 79, 36, 89, 101, 83, 4, 122
    )

    fun isFileMesh(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        val prefix = String(bytes, 0, 8, StandardCharsets.US_ASCII)
        return prefix == "version "
    }

    fun decodeFileMesh(bytes: ByteArray): DecodedMesh? {
        if (!isFileMesh(bytes)) return null
        val nlIdx = bytes.indexOf('\n'.code.toByte())
        if (nlIdx < 10) return null
        val verLine = String(bytes, 0, nlIdx, StandardCharsets.US_ASCII).trim()
        val bodyStart = nlIdx + 1

        return runCatching {
            when {
                verLine.startsWith("version 1.") -> {
                    val scale = if (verLine == "version 1.00") 0.5f else 1.0f
                    parseAsciiV1(String(bytes, bodyStart, bytes.size - bodyStart, StandardCharsets.UTF_8), scale)
                }
                verLine.startsWith("version 2.") -> parseBinaryV2(bytes, bodyStart)
                verLine.startsWith("version 3.") -> parseBinaryV3(bytes, bodyStart)
                verLine.startsWith("version 4.") -> parseBinaryV4Or5(bytes, bodyStart, isV5 = false)
                verLine.startsWith("version 5.") -> parseBinaryV4Or5(bytes, bodyStart, isV5 = true)
                else -> null
            }
        }.getOrNull()
    }

    private fun parseAsciiV1(text: String, scale: Float): DecodedMesh? {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.size < 2) return null
        val numFaces = lines[0].toIntOrNull() ?: return null
        val data = lines[1]
        val tokens = data.split(']', '[').map { it.trim() }.filter { it.isNotEmpty() }
        val expectedVerts = numFaces * 3
        if (tokens.size < expectedVerts * 3) return null

        val verts = FloatArray(expectedVerts * 9)
        val idx = IntArray(expectedVerts)
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE

        for (i in 0 until expectedVerts) {
            val pos = parseFloatTriple(tokens[i * 3])
            val norm = parseFloatTriple(tokens[i * 3 + 1])
            val uv = parseFloatTriple(tokens[i * 3 + 2])
            val px = pos[0] * scale
            val py = pos[1] * scale
            val pz = pos[2] * scale
            minX = min(minX, px); minY = min(minY, py); minZ = min(minZ, pz)
            maxX = max(maxX, px); maxY = max(maxY, py); maxZ = max(maxZ, pz)

            val off = i * 9
            verts[off] = px; verts[off + 1] = py; verts[off + 2] = pz
            verts[off + 3] = norm[0]; verts[off + 4] = norm[1]; verts[off + 5] = norm[2]
            verts[off + 6] = uv[0]; verts[off + 7] = 1f - uv[1]; verts[off + 8] = 0f
            idx[i] = i
        }
        return DecodedMesh(verts, idx, Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
    }

    private fun parseFloatTriple(csv: String): FloatArray {
        val parts = csv.split(',')
        return floatArrayOf(
            parts.getOrNull(0)?.trim()?.toFloatOrNull() ?: 0f,
            parts.getOrNull(1)?.trim()?.toFloatOrNull() ?: 0f,
            parts.getOrNull(2)?.trim()?.toFloatOrNull() ?: 0f
        )
    }

    private fun parseBinaryV2(bytes: ByteArray, offset: Int): DecodedMesh? {
        val buf = ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = buf.short.toInt() and 0xFFFF
        val vertSize = buf.get().toInt() and 0xFF
        val faceSize = buf.get().toInt() and 0xFF
        val numVerts = buf.int
        val numFaces = buf.int
        if (numVerts <= 0 || numFaces <= 0 || numVerts > 250_000 || numFaces > 500_000) return null
        buf.position(offset + headerSize)
        return readVerticesAndFaces(buf, numVerts, vertSize, numFaces, faceSize, boneSkipBytes = 0)
    }

    private fun parseBinaryV3(bytes: ByteArray, offset: Int): DecodedMesh? {
        val buf = ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = buf.short.toInt() and 0xFFFF
        val vertSize = buf.get().toInt() and 0xFF
        val faceSize = buf.get().toInt() and 0xFF
        val sizeofLod = buf.short.toInt() and 0xFFFF
        val numLods = buf.short.toInt() and 0xFFFF
        val numVerts = buf.int
        val numFaces = buf.int
        if (numVerts <= 0 || numFaces <= 0 || numVerts > 250_000 || numFaces > 500_000) return null
        buf.position(offset + headerSize)
        val mesh = readVerticesAndFaces(buf, numVerts, vertSize, numFaces, faceSize, boneSkipBytes = 0)
        // If LOD table exists, LOD 0 face count can be smaller than total faces; clamp if needed
        if (mesh != null && numLods >= 2 && buf.remaining() >= sizeofLod * 2) {
            val lod0Start = buf.int
            val lod0End = buf.int
            if (lod0Start == 0 && lod0End in 1..numFaces) {
                return mesh.copy(indices = mesh.indices.copyOf(lod0End * 3))
            }
        }
        return mesh
    }

    private fun parseBinaryV4Or5(bytes: ByteArray, offset: Int, isV5: Boolean): DecodedMesh? {
        val buf = ByteBuffer.wrap(bytes, offset, bytes.size - offset).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = buf.short.toInt() and 0xFFFF
        buf.short // lodType
        val numVerts = buf.int
        val numFaces = buf.int
        val numLods = buf.short.toInt() and 0xFFFF
        val numBones = buf.short.toInt() and 0xFFFF
        buf.int // sizeofBoneNames
        buf.short // numSubsets
        buf.get() // numHighQualityLods
        buf.get() // unused
        if (isV5 && buf.remaining() >= 8) {
            buf.int // facsDataFormat
            buf.int // facsDataSize
        }
        if (numVerts <= 0 || numFaces <= 0 || numVerts > 250_000 || numFaces > 500_000) return null
        buf.position(offset + headerSize)
        val boneBytes = if (numBones > 0) numVerts * 8 else 0
        val mesh = readVerticesAndFaces(buf, numVerts, 40, numFaces, 12, boneSkipBytes = boneBytes)
        if (mesh != null && numLods >= 2 && buf.remaining() >= 8) {
            val lod0Start = buf.int
            val lod0End = buf.int
            if (lod0Start == 0 && lod0End in 1..numFaces) {
                return mesh.copy(indices = mesh.indices.copyOf(lod0End * 3))
            }
        }
        return mesh
    }

    private fun readVerticesAndFaces(
        buf: ByteBuffer,
        numVerts: Int,
        vertSize: Int,
        numFaces: Int,
        faceSize: Int,
        boneSkipBytes: Int
    ): DecodedMesh? {
        val neededVertBytes = numVerts * vertSize
        if (buf.remaining() < neededVertBytes + boneSkipBytes + numFaces * faceSize) return null

        val verts = FloatArray(numVerts * 9)
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE

        val baseVertPos = buf.position()
        for (i in 0 until numVerts) {
            buf.position(baseVertPos + i * vertSize)
            val px = buf.float
            val py = buf.float
            val pz = buf.float
            val nx = buf.float
            val ny = buf.float
            val nz = buf.float
            val u = buf.float
            val v = buf.float

            minX = min(minX, px); minY = min(minY, py); minZ = min(minZ, pz)
            maxX = max(maxX, px); maxY = max(maxY, py); maxZ = max(maxZ, pz)

            val off = i * 9
            verts[off] = px; verts[off + 1] = py; verts[off + 2] = pz
            verts[off + 3] = nx; verts[off + 4] = ny; verts[off + 5] = nz
            verts[off + 6] = u; verts[off + 7] = v; verts[off + 8] = 0f
        }

        buf.position(baseVertPos + neededVertBytes + boneSkipBytes)
        val idx = IntArray(numFaces * 3)
        for (f in 0 until numFaces) {
            val a = buf.int
            val b = buf.int
            val c = buf.int
            if (faceSize > 12) buf.position(buf.position() + (faceSize - 12))
            idx[f * 3] = a.coerceIn(0, numVerts - 1)
            idx[f * 3 + 1] = b.coerceIn(0, numVerts - 1)
            idx[f * 3 + 2] = c.coerceIn(0, numVerts - 1)
        }
        return DecodedMesh(verts, idx, Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
    }

    /**
     * Decodes obfuscated CSGMDL UnionOperation MeshData (v2/v3) by unmasking the 31-byte XOR noise cycle.
     */
    fun decodeUnionMeshData(raw: ByteArray): DecodedMesh? {
        if (raw.size < 32) return null
        val unmasked = ByteArray(raw.size) { i ->
            (raw[i].toInt() xor CSG_XOR_KEY[i % CSG_XOR_KEY.size]).toByte()
        }
        // Check if cleartext starts with CSGMDL
        val magic = String(unmasked, 0, 6, StandardCharsets.US_ASCII)
        val data = if (magic == "CSGMDL") unmasked else raw
        if (String(data, 0, 6, StandardCharsets.US_ASCII) != "CSGMDL") return null

        return runCatching {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(6)
            val version = buf.int
            if (version != 2 && version != 3 && version != 4 && version != 5) return@runCatching null

            // CSGMDL v2/v3 layout: skip 16-byte hash (or 32-byte in v4+) and probe vertex block
            // Search for standard CSG Mesh2 stride marker (84 bytes/vertex or vertexCount followed by 84u)
            val startScan = buf.position()
            for (probe in startScan..(data.size - 24).coerceAtMost(startScan + 128)) {
                buf.position(probe)
                val vCount = buf.int
                val vStride = buf.int
                if (vCount in 3..100_000 && (vStride == 84 || vStride == 40 || vStride == 36)) {
                    val vBytes = vCount * vStride
                    if (probe + 8 + vBytes + 4 <= data.size) {
                        val verts = FloatArray(vCount * 9)
                        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
                        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
                        for (i in 0 until vCount) {
                            buf.position(probe + 8 + i * vStride)
                            val px = buf.float; val py = buf.float; val pz = buf.float
                            val nx = buf.float; val ny = buf.float; val nz = buf.float
                            minX = min(minX, px); minY = min(minY, py); minZ = min(minZ, pz)
                            maxX = max(maxX, px); maxY = max(maxY, py); maxZ = max(maxZ, pz)
                            val off = i * 9
                            verts[off] = px; verts[off + 1] = py; verts[off + 2] = pz
                            verts[off + 3] = nx; verts[off + 4] = ny; verts[off + 5] = nz
                            verts[off + 6] = 0f; verts[off + 7] = 0f; verts[off + 8] = 0f
                        }
                        buf.position(probe + 8 + vBytes)
                        val indexCount = buf.int
                        if (indexCount in 3..300_000 && buf.remaining() >= indexCount * 4) {
                            val idx = IntArray(indexCount)
                            for (k in 0 until indexCount) {
                                idx[k] = buf.int.coerceIn(0, vCount - 1)
                            }
                            return@runCatching DecodedMesh(verts, idx, Vec3(minX, minY, minZ), Vec3(maxX, maxY, maxZ))
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    /**
     * Fallback for UnionOperations without decoded CSGMDL: parses ChildData embedded .rbxm primitive parts.
     */
    fun extractUnionChildParts(childData: ByteArray): List<RbxInstance> {
        if (!RbxlBinaryParser.isBinaryRbxl(childData)) return emptyList()
        return runCatching {
            val parsed = RbxlBinaryParser.parse(childData)
            parsed.root.getDescendants().filter { it.isBasePart }
        }.getOrDefault(emptyList())
    }
}
