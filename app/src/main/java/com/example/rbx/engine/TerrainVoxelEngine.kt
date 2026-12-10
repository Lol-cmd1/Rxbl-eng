package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.Vec3
import com.github.luben.zstd.Zstd
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Decodes Roblox Studio Terrain.SmoothGrid & MaterialColors blobs, maintains mutable 4-stud voxel chunks,
 * generates smooth Surface Nets triangle meshes (solid terrain + water surface), and provides fast
 * interpolated SDF collision + raycasting for physics and Luau spatial queries.
 */
class TerrainVoxelEngine {

    companion object {
        const val VOXEL_SIZE = 4f
        const val CHUNK_DIM = 16
        const val CHUNK_SIZE_STUDS = VOXEL_SIZE * CHUNK_DIM // 64 studs

        private val STUDIO_MATERIAL_ORDER = arrayOf(
            RbxMaterial.Grass, RbxMaterial.Sand, RbxMaterial.Rock, RbxMaterial.Water,
            RbxMaterial.Ground, RbxMaterial.Mud, RbxMaterial.Cobblestone, RbxMaterial.WoodPlanks,
            RbxMaterial.Slate, RbxMaterial.Concrete, RbxMaterial.Brick, RbxMaterial.Snow,
            RbxMaterial.Ice, RbxMaterial.Glacier, RbxMaterial.Sandstone, RbxMaterial.Limestone,
            RbxMaterial.Basalt, RbxMaterial.Salt, RbxMaterial.Asphalt, RbxMaterial.Pavement,
            RbxMaterial.CrackedLava, RbxMaterial.LeafyGrass
        )

        fun defaultColorForMaterial(mat: RbxMaterial): Color3 = when (mat) {
            RbxMaterial.Water -> Color3.fromRgb(18, 128, 184)
            RbxMaterial.Grass -> Color3.fromRgb(75, 151, 75)
            RbxMaterial.LeafyGrass -> Color3.fromRgb(105, 154, 65)
            RbxMaterial.Sand -> Color3.fromRgb(218, 198, 134)
            RbxMaterial.Sandstone -> Color3.fromRgb(185, 134, 92)
            RbxMaterial.Snow -> Color3.fromRgb(235, 240, 246)
            RbxMaterial.Ice, RbxMaterial.Glacier -> Color3.fromRgb(178, 218, 240)
            RbxMaterial.Mud -> Color3.fromRgb(94, 70, 53)
            RbxMaterial.Ground -> Color3.fromRgb(118, 92, 68)
            RbxMaterial.Slate -> Color3.fromRgb(88, 92, 99)
            RbxMaterial.Rock -> Color3.fromRgb(105, 102, 99)
            RbxMaterial.Cobblestone -> Color3.fromRgb(122, 122, 122)
            RbxMaterial.Granite -> Color3.fromRgb(128, 114, 106)
            RbxMaterial.Limestone -> Color3.fromRgb(206, 200, 180)
            RbxMaterial.Basalt -> Color3.fromRgb(48, 48, 52)
            RbxMaterial.Pebble -> Color3.fromRgb(136, 134, 128)
            RbxMaterial.CrackedLava -> Color3.fromRgb(215, 86, 30)
            RbxMaterial.Brick -> Color3.fromRgb(163, 75, 75)
            RbxMaterial.WoodPlanks -> Color3.fromRgb(148, 102, 62)
            RbxMaterial.Concrete -> Color3.fromRgb(155, 155, 152)
            RbxMaterial.Asphalt -> Color3.fromRgb(64, 66, 70)
            RbxMaterial.Pavement -> Color3.fromRgb(134, 134, 132)
            RbxMaterial.Salt -> Color3.fromRgb(242, 242, 236)
            else -> Color3.fromRgb(128, 134, 138)
        }

        private fun packChunkKey(cx: Int, cy: Int, cz: Int): Long {
            val x = (cx + 1024L) and 0x1FFFFFL
            val y = (cy + 1024L) and 0x1FFFFFL
            val z = (cz + 1024L) and 0x1FFFFFL
            return x or (y shl 21) or (z shl 42)
        }

        private fun unpackChunkKey(key: Long): Triple<Int, Int, Int> {
            val x = ((key and 0x1FFFFFL) - 1024L).toInt()
            val y = (((key ushr 21) and 0x1FFFFFL) - 1024L).toInt()
            val z = (((key ushr 42) and 0x1FFFFFL) - 1024L).toInt()
            return Triple(x, y, z)
        }
    }

    data class TerrainChunkMesh(
        val chunkKey: Long,
        val solidVertices: FloatArray, // 11 floats/vert: pos(3), norm(3), uv(2), rgb(3)
        val solidIndices: IntArray,
        val waterVertices: FloatArray,
        val waterIndices: IntArray,
        val boundsCenter: Vec3,
        val boundsRadius: Float
    )

    private class VoxelChunk(val cx: Int, val cy: Int, val cz: Int) {
        val occupancy = FloatArray(CHUNK_DIM * CHUNK_DIM * CHUNK_DIM)
        val materials = Array(CHUNK_DIM * CHUNK_DIM * CHUNK_DIM) { RbxMaterial.Air }
        var nonAirCount = 0
        var dirty = true
        var cachedMesh: TerrainChunkMesh? = null

        inline fun index(lx: Int, ly: Int, lz: Int): Int = (ly * CHUNK_DIM + lz) * CHUNK_DIM + lx
    }

    private val chunks = HashMap<Long, VoxelChunk>()
    private val materialColorOverrides = HashMap<RbxMaterial, Color3>()
    var waterColor: Color3 = defaultColorForMaterial(RbxMaterial.Water)
    var meshVersion: Int = 0
        private set

    val hasVoxels: Boolean get() = chunks.values.any { it.nonAirCount > 0 }

    fun parseMaterialColors(blob: ByteArray?) {
        if (blob == null || blob.size < 3) return
        materialColorOverrides.clear()
        val numColors = blob.size / 3
        for (i in 0 until min(numColors, STUDIO_MATERIAL_ORDER.size)) {
            val off = i * 3
            val r = blob[off].toInt() and 0xFF
            val g = blob[off + 1].toInt() and 0xFF
            val b = blob[off + 2].toInt() and 0xFF
            if (r != 0 || g != 0 || b != 0) {
                materialColorOverrides[STUDIO_MATERIAL_ORDER[i]] = Color3.fromRgb(r, g, b)
            }
        }
        waterColor = materialColorOverrides[RbxMaterial.Water] ?: defaultColorForMaterial(RbxMaterial.Water)
        markAllDirty()
    }

    fun materialColor(mat: RbxMaterial): Color3 {
        if (mat == RbxMaterial.Water) return waterColor
        return materialColorOverrides[mat] ?: defaultColorForMaterial(mat)
    }

    /**
     * Decodes Roblox Studio Terrain.SmoothGrid binary blobs (supporting uncompressed/deflate/zstd chunk payloads).
     */
    fun loadSmoothGrid(blob: ByteArray?) {
        if (blob == null || blob.size < 8) return
        val data = maybeDecompressSmoothGrid(blob)
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

        // Format A: Roblox Studio SmoothGrid v2/v3 header: version(short/int), chunk entries...
        // Format B: Simple Blox chunk stream header: "SGVD" or chunkCount records [cx, cy, cz, compressedLen, rle...]
        if (data.size >= 16 && data[0] == 'S'.code.toByte() && data[1] == 'G'.code.toByte() &&
            data[2] == 'V'.code.toByte() && data[3] == 'D'.code.toByte()
        ) {
            buf.position(4)
            val chunkCount = buf.int.coerceIn(0, 4096)
            repeat(chunkCount) {
                if (buf.remaining() < 16) return@repeat
                val cx = buf.int
                val cy = buf.int
                val cz = buf.int
                val runCount = buf.int.coerceIn(0, CHUNK_DIM * CHUNK_DIM * CHUNK_DIM)
                var cell = 0
                repeat(runCount) {
                    if (buf.remaining() < 3) return@repeat
                    val matId = buf.get().toInt() and 0xFF
                    val occByte = buf.get().toInt() and 0xFF
                    val lenByte = (buf.get().toInt() and 0xFF).coerceAtLeast(1)
                    val mat = materialFromVoxelByte(matId)
                    val occ = occByte / 255f
                    repeat(lenByte) {
                        if (cell < CHUNK_DIM * CHUNK_DIM * CHUNK_DIM) {
                            val ly = cell / (CHUNK_DIM * CHUNK_DIM)
                            val rem = cell % (CHUNK_DIM * CHUNK_DIM)
                            val lz = rem / CHUNK_DIM
                            val lx = rem % CHUNK_DIM
                            setVoxel(cx * CHUNK_DIM + lx, cy * CHUNK_DIM + ly, cz * CHUNK_DIM + lz, mat, occ)
                            cell++
                        }
                    }
                }
            }
            markAllDirty()
            return
        }

        // Studio SmoothGrid binary format: version (4 bytes, usually 1..4), then chunk blocks
        runCatching {
            buf.position(0)
            val version = buf.short.toInt() and 0xFFFF
            if (version in 1..6 && buf.remaining() >= 6) {
                while (buf.remaining() >= 14) {
                    val mark = buf.get().toInt() and 0xFF
                    if (mark == 0) break
                    val cx = buf.int
                    val cy = buf.int
                    val cz = buf.int
                    if (abs(cx) > 200 || abs(cy) > 200 || abs(cz) > 200 || buf.remaining() < 2) break
                    val dim = buf.short.toInt() and 0xFFFF
                    if (dim !in 1..32) break
                    val matCount = buf.int.coerceIn(0, 64)
                    val palette = Array(matCount) { RbxMaterial.Grass }
                    for (m in 0 until matCount) {
                        if (!buf.hasRemaining()) break
                        palette[m] = materialFromVoxelByte(buf.get().toInt() and 0xFF)
                    }
                    val totalCells = dim * dim * dim
                    val cellDataLen = buf.int.coerceIn(0, totalCells * 2 + 64)
                    if (buf.remaining() < cellDataLen) break
                    val cellBytes = ByteArray(cellDataLen)
                    buf.get(cellBytes)
                    val decoded = inflateSmoothGridChunk(cellBytes, totalCells * 2)
                    val step = if (decoded.size >= totalCells * 2) 2 else 1
                    for (idx in 0 until min(totalCells, decoded.size / step)) {
                        val matIdx = decoded[idx * step].toInt() and 0xFF
                        val occByte = if (step == 2) (decoded[idx * step + 1].toInt() and 0xFF) else if (matIdx > 0) 255 else 0
                        if (occByte > 0 && matIdx > 0) {
                            val mat = palette.getOrElse(matIdx - 1) { materialFromVoxelByte(matIdx) }
                            val ly = idx / (dim * dim)
                            val rem = idx % (dim * dim)
                            val lz = rem / dim
                            val lx = rem % dim
                            setVoxel(cx * CHUNK_DIM + lx, cy * CHUNK_DIM + ly, cz * CHUNK_DIM + lz, mat, occByte / 255f)
                        }
                    }
                }
            }
        }
        markAllDirty()
    }

    private fun maybeDecompressSmoothGrid(blob: ByteArray): ByteArray {
        if (blob.size >= 4 && (blob[0].toInt() and 0xFF) == 0x28 && (blob[1].toInt() and 0xFF) == 0xB5 &&
            (blob[2].toInt() and 0xFF) == 0x2F && (blob[3].toInt() and 0xFF) == 0xFD
        ) {
            return runCatching {
                val outSize = Zstd.decompressedSize(blob).toInt().coerceIn(64, 32 * 1024 * 1024)
                val out = ByteArray(outSize)
                val n = Zstd.decompress(out, blob)
                if (Zstd.isError(n)) blob else out.copyOf(n.toInt())
            }.getOrDefault(blob)
        }
        return blob
    }

    private fun inflateSmoothGridChunk(raw: ByteArray, expectedBytes: Int): ByteArray {
        if (raw.size >= expectedBytes) return raw
        if (raw.size >= 4 && (raw[0].toInt() and 0xFF) == 0x28 && (raw[1].toInt() and 0xFF) == 0xB5) {
            return runCatching {
                val dst = ByteArray(expectedBytes)
                val n = Zstd.decompress(dst, raw)
                if (Zstd.isError(n)) raw else dst
            }.getOrDefault(raw)
        }
        return runCatching {
            val inflater = Inflater()
            inflater.setInput(raw)
            val baos = ByteArrayOutputStream(expectedBytes)
            val tmp = ByteArray(1024)
            while (!inflater.finished()) {
                val count = inflater.inflate(tmp)
                if (count == 0) break
                baos.write(tmp, 0, count)
            }
            inflater.end()
            val arr = baos.toByteArray()
            if (arr.isEmpty()) raw else arr
        }.getOrDefault(raw)
    }

    private fun materialFromVoxelByte(b: Int): RbxMaterial = when (b) {
        0 -> RbxMaterial.Air
        1 -> RbxMaterial.Grass
        2 -> RbxMaterial.Sand
        3 -> RbxMaterial.Rock
        4 -> RbxMaterial.Water
        5 -> RbxMaterial.Ground
        6 -> RbxMaterial.Mud
        7 -> RbxMaterial.Cobblestone
        8 -> RbxMaterial.WoodPlanks
        9 -> RbxMaterial.Slate
        10 -> RbxMaterial.Concrete
        11 -> RbxMaterial.Brick
        12 -> RbxMaterial.Snow
        13 -> RbxMaterial.Ice
        14 -> RbxMaterial.Glacier
        15 -> RbxMaterial.Sandstone
        16 -> RbxMaterial.Limestone
        17 -> RbxMaterial.Basalt
        18 -> RbxMaterial.Salt
        19 -> RbxMaterial.Asphalt
        20 -> RbxMaterial.Pavement
        21 -> RbxMaterial.CrackedLava
        22 -> RbxMaterial.LeafyGrass
        else -> RbxMaterial.Grass
    }

    fun setVoxel(gx: Int, gy: Int, gz: Int, material: RbxMaterial, occupancy: Float) {
        val occ = occupancy.coerceIn(0f, 1f)
        val effMat = if (occ <= 0.01f || material == RbxMaterial.Air) RbxMaterial.Air else material
        val cx = floor(gx.toDouble() / CHUNK_DIM).toInt()
        val cy = floor(gy.toDouble() / CHUNK_DIM).toInt()
        val cz = floor(gz.toDouble() / CHUNK_DIM).toInt()
        val lx = ((gx % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        val ly = ((gy % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        val lz = ((gz % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM

        val key = packChunkKey(cx, cy, cz)
        val chunk = chunks[key]
        if (effMat == RbxMaterial.Air) {
            if (chunk == null) return
            val idx = chunk.index(lx, ly, lz)
            if (chunk.materials[idx] != RbxMaterial.Air) {
                chunk.materials[idx] = RbxMaterial.Air
                chunk.occupancy[idx] = 0f
                chunk.nonAirCount = (chunk.nonAirCount - 1).coerceAtLeast(0)
                markNeighborhoodDirty(cx, cy, cz, lx, ly, lz)
            }
            return
        }

        val target = chunk ?: VoxelChunk(cx, cy, cz).also { chunks[key] = it }
        val idx = target.index(lx, ly, lz)
        val wasAir = target.materials[idx] == RbxMaterial.Air
        target.materials[idx] = effMat
        target.occupancy[idx] = occ
        if (wasAir) target.nonAirCount++
        markNeighborhoodDirty(cx, cy, cz, lx, ly, lz)
    }

    private fun markNeighborhoodDirty(cx: Int, cy: Int, cz: Int, lx: Int, ly: Int, lz: Int) {
        chunks[packChunkKey(cx, cy, cz)]?.dirty = true
        if (lx == 0) chunks[packChunkKey(cx - 1, cy, cz)]?.dirty = true
        if (ly == 0) chunks[packChunkKey(cx, cy - 1, cz)]?.dirty = true
        if (lz == 0) chunks[packChunkKey(cx, cy, cz - 1)]?.dirty = true
        if (lx == CHUNK_DIM - 1) chunks[packChunkKey(cx + 1, cy, cz)]?.dirty = true
        if (ly == CHUNK_DIM - 1) chunks[packChunkKey(cx, cy + 1, cz)]?.dirty = true
        if (lz == CHUNK_DIM - 1) chunks[packChunkKey(cx, cy, cz + 1)]?.dirty = true
        meshVersion++
    }

    private fun markAllDirty() {
        for (c in chunks.values) c.dirty = true
        meshVersion++
    }

    fun getOccupancy(gx: Int, gy: Int, gz: Int): Float {
        val cx = floor(gx.toDouble() / CHUNK_DIM).toInt()
        val cy = floor(gy.toDouble() / CHUNK_DIM).toInt()
        val cz = floor(gz.toDouble() / CHUNK_DIM).toInt()
        val chunk = chunks[packChunkKey(cx, cy, cz)] ?: return 0f
        val lx = ((gx % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        val ly = ((gy % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        val lz = ((gz % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        return chunk.occupancy[chunk.index(lx, ly, lz)]
    }

    fun getMaterial(gx: Int, gy: Int, gz: Int): RbxMaterial {
        val cx = floor(gx.toDouble() / CHUNK_DIM).toInt()
        val cy = floor(gy.toDouble() / CHUNK_DIM).toInt()
        val cz = floor(gz.toDouble() / CHUNK_DIM).toInt()
        val chunk = chunks[packChunkKey(cx, cy, cz)] ?: return RbxMaterial.Air
        val lx = ((gx % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        val ly = ((gy % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        val lz = ((gz % CHUNK_DIM) + CHUNK_DIM) % CHUNK_DIM
        return chunk.materials[chunk.index(lx, ly, lz)]
    }

    fun fillBlock(cf: CFrame, size: Vec3, mat: RbxMaterial) {
        val half = size * 0.5f
        val r = half.length() + VOXEL_SIZE
        val minGx = floor((cf.position.x - r) / VOXEL_SIZE).toInt()
        val maxGx = ceil((cf.position.x + r) / VOXEL_SIZE).toInt()
        val minGy = floor((cf.position.y - r) / VOXEL_SIZE).toInt()
        val maxGy = ceil((cf.position.y + r) / VOXEL_SIZE).toInt()
        val minGz = floor((cf.position.z - r) / VOXEL_SIZE).toInt()
        val maxGz = ceil((cf.position.z + r) / VOXEL_SIZE).toInt()

        for (gy in minGy..maxGy) {
            val wy = (gy + 0.5f) * VOXEL_SIZE
            for (gz in minGz..maxGz) {
                val wz = (gz + 0.5f) * VOXEL_SIZE
                for (gx in minGx..maxGx) {
                    val wx = (gx + 0.5f) * VOXEL_SIZE
                    val local = cf.pointToObjectSpace(Vec3(wx, wy, wz))
                    val dx = half.x - abs(local.x)
                    val dy = half.y - abs(local.y)
                    val dz = half.z - abs(local.z)
                    val minMargin = min(dx, min(dy, dz))
                    if (minMargin > -VOXEL_SIZE * 0.5f) {
                        val occ = ((minMargin + VOXEL_SIZE * 0.5f) / VOXEL_SIZE).coerceIn(0f, 1f)
                        if (mat == RbxMaterial.Air || occ >= 0.05f) {
                            setVoxel(gx, gy, gz, mat, if (mat == RbxMaterial.Air) 0f else occ)
                        }
                    }
                }
            }
        }
    }

    fun fillBall(center: Vec3, radius: Float, mat: RbxMaterial) {
        val rPad = radius + VOXEL_SIZE
        val minGx = floor((center.x - rPad) / VOXEL_SIZE).toInt()
        val maxGx = ceil((center.x + rPad) / VOXEL_SIZE).toInt()
        val minGy = floor((center.y - rPad) / VOXEL_SIZE).toInt()
        val maxGy = ceil((center.y + rPad) / VOXEL_SIZE).toInt()
        val minGz = floor((center.z - rPad) / VOXEL_SIZE).toInt()
        val maxGz = ceil((center.z + rPad) / VOXEL_SIZE).toInt()

        for (gy in minGy..maxGy) {
            val wy = (gy + 0.5f) * VOXEL_SIZE
            for (gz in minGz..maxGz) {
                val wz = (gz + 0.5f) * VOXEL_SIZE
                for (gx in minGx..maxGx) {
                    val wx = (gx + 0.5f) * VOXEL_SIZE
                    val dist = (Vec3(wx, wy, wz) - center).length()
                    val margin = radius - dist
                    if (margin > -VOXEL_SIZE * 0.5f) {
                        val occ = ((margin + VOXEL_SIZE * 0.5f) / VOXEL_SIZE).coerceIn(0f, 1f)
                        if (mat == RbxMaterial.Air || occ >= 0.05f) {
                            setVoxel(gx, gy, gz, mat, if (mat == RbxMaterial.Air) 0f else occ)
                        }
                    }
                }
            }
        }
    }

    fun fillCylinder(cf: CFrame, height: Float, radius: Float, mat: RbxMaterial) {
        val halfH = height * 0.5f
        val r = sqrt(halfH * halfH + radius * radius) + VOXEL_SIZE
        val minGx = floor((cf.position.x - r) / VOXEL_SIZE).toInt()
        val maxGx = ceil((cf.position.x + r) / VOXEL_SIZE).toInt()
        val minGy = floor((cf.position.y - r) / VOXEL_SIZE).toInt()
        val maxGy = ceil((cf.position.y + r) / VOXEL_SIZE).toInt()
        val minGz = floor((cf.position.z - r) / VOXEL_SIZE).toInt()
        val maxGz = ceil((cf.position.z + r) / VOXEL_SIZE).toInt()

        for (gy in minGy..maxGy) {
            val wy = (gy + 0.5f) * VOXEL_SIZE
            for (gz in minGz..maxGz) {
                val wz = (gz + 0.5f) * VOXEL_SIZE
                for (gx in minGx..maxGx) {
                    val wx = (gx + 0.5f) * VOXEL_SIZE
                    val local = cf.pointToObjectSpace(Vec3(wx, wy, wz))
                    val radialMargin = radius - sqrt(local.x * local.x + local.z * local.z)
                    val vertMargin = halfH - abs(local.y)
                    val margin = min(radialMargin, vertMargin)
                    if (margin > -VOXEL_SIZE * 0.5f) {
                        val occ = ((margin + VOXEL_SIZE * 0.5f) / VOXEL_SIZE).coerceIn(0f, 1f)
                        if (mat == RbxMaterial.Air || occ >= 0.05f) {
                            setVoxel(gx, gy, gz, mat, if (mat == RbxMaterial.Air) 0f else occ)
                        }
                    }
                }
            }
        }
    }

    fun fillWedge(cf: CFrame, size: Vec3, mat: RbxMaterial) {
        val half = size * 0.5f
        val r = half.length() + VOXEL_SIZE
        val minGx = floor((cf.position.x - r) / VOXEL_SIZE).toInt()
        val maxGx = ceil((cf.position.x + r) / VOXEL_SIZE).toInt()
        val minGy = floor((cf.position.y - r) / VOXEL_SIZE).toInt()
        val maxGy = ceil((cf.position.y + r) / VOXEL_SIZE).toInt()
        val minGz = floor((cf.position.z - r) / VOXEL_SIZE).toInt()
        val maxGz = ceil((cf.position.z + r) / VOXEL_SIZE).toInt()

        for (gy in minGy..maxGy) {
            val wy = (gy + 0.5f) * VOXEL_SIZE
            for (gz in minGz..maxGz) {
                val wz = (gz + 0.5f) * VOXEL_SIZE
                for (gx in minGx..maxGx) {
                    val wx = (gx + 0.5f) * VOXEL_SIZE
                    val local = cf.pointToObjectSpace(Vec3(wx, wy, wz))
                    val slopeY = (local.z / half.z.coerceAtLeast(0.01f)) * half.y
                    val inBox = min(half.x - abs(local.x), min(half.z - abs(local.z), min(local.y + half.y, slopeY - local.y)))
                    if (inBox > -VOXEL_SIZE * 0.5f) {
                        val occ = ((inBox + VOXEL_SIZE * 0.5f) / VOXEL_SIZE).coerceIn(0f, 1f)
                        if (mat == RbxMaterial.Air || occ >= 0.05f) {
                            setVoxel(gx, gy, gz, mat, if (mat == RbxMaterial.Air) 0f else occ)
                        }
                    }
                }
            }
        }
    }

    fun readVoxels(minWorld: Vec3, maxWorld: Vec3): Pair<Array<Array<Array<RbxMaterial>>>, Array<Array<FloatArray>>> {
        val minGx = floor(minWorld.x / VOXEL_SIZE).toInt()
        val minGy = floor(minWorld.y / VOXEL_SIZE).toInt()
        val minGz = floor(minWorld.z / VOXEL_SIZE).toInt()
        val sx = max(1, ceil(maxWorld.x / VOXEL_SIZE).toInt() - minGx).coerceAtMost(64)
        val sy = max(1, ceil(maxWorld.y / VOXEL_SIZE).toInt() - minGy).coerceAtMost(64)
        val sz = max(1, ceil(maxWorld.z / VOXEL_SIZE).toInt() - minGz).coerceAtMost(64)

        val mats = Array(sx) { x ->
            Array(sy) { y ->
                Array(sz) { z ->
                    getMaterial(minGx + x, minGy + y, minGz + z)
                }
            }
        }
        val occs = Array(sx) { x ->
            Array(sy) { y ->
                FloatArray(sz) { z ->
                    getOccupancy(minGx + x, minGy + y, minGz + z)
                }
            }
        }
        return mats to occs
    }

    fun writeVoxels(minWorld: Vec3, mats: Array<Array<Array<RbxMaterial>>>, occs: Array<Array<FloatArray>>) {
        val minGx = floor(minWorld.x / VOXEL_SIZE).toInt()
        val minGy = floor(minWorld.y / VOXEL_SIZE).toInt()
        val minGz = floor(minWorld.z / VOXEL_SIZE).toInt()
        for (x in mats.indices) {
            for (y in mats[x].indices) {
                for (z in mats[x][y].indices) {
                    val m = mats[x][y][z]
                    val o = occs.getOrNull(x)?.getOrNull(y)?.getOrNull(z) ?: if (m == RbxMaterial.Air) 0f else 1f
                    setVoxel(minGx + x, minGy + y, minGz + z, m, o)
                }
            }
        }
    }

    fun clear() {
        chunks.clear()
        meshVersion++
    }

    fun sampleOccupancySmooth(worldPos: Vec3, includeWater: Boolean): Float {
        val fx = worldPos.x / VOXEL_SIZE - 0.5f
        val fy = worldPos.y / VOXEL_SIZE - 0.5f
        val fz = worldPos.z / VOXEL_SIZE - 0.5f
        val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt(); val z0 = floor(fz).toInt()
        val tx = fx - x0; val ty = fy - y0; val tz = fz - z0

        fun sample(gx: Int, gy: Int, gz: Int): Float {
            val mat = getMaterial(gx, gy, gz)
            if (!includeWater && mat == RbxMaterial.Water) return 0f
            return getOccupancy(gx, gy, gz)
        }

        val c000 = sample(x0, y0, z0)
        val c100 = sample(x0 + 1, y0, z0)
        val c010 = sample(x0, y0 + 1, z0)
        val c110 = sample(x0 + 1, y0 + 1, z0)
        val c001 = sample(x0, y0, z0 + 1)
        val c101 = sample(x0 + 1, y0, z0 + 1)
        val c011 = sample(x0, y0 + 1, z0 + 1)
        val c111 = sample(x0 + 1, y0 + 1, z0 + 1)

        val c00 = c000 + (c100 - c000) * tx
        val c10 = c010 + (c110 - c010) * tx
        val c01 = c001 + (c101 - c001) * tx
        val c11 = c011 + (c111 - c011) * tx
        val c0 = c00 + (c10 - c00) * ty
        val c1 = c01 + (c11 - c01) * ty
        return c0 + (c1 - c0) * tz
    }

    fun sampleGradientNormal(worldPos: Vec3, includeWater: Boolean = false): Vec3 {
        val e = 0.65f
        val gx = sampleOccupancySmooth(Vec3(worldPos.x - e, worldPos.y, worldPos.z), includeWater) -
            sampleOccupancySmooth(Vec3(worldPos.x + e, worldPos.y, worldPos.z), includeWater)
        val gy = sampleOccupancySmooth(Vec3(worldPos.x, worldPos.y - e, worldPos.z), includeWater) -
            sampleOccupancySmooth(Vec3(worldPos.x, worldPos.y + e, worldPos.z), includeWater)
        val gz = sampleOccupancySmooth(Vec3(worldPos.x, worldPos.y, worldPos.z - e), includeWater) -
            sampleOccupancySmooth(Vec3(worldPos.x, worldPos.y, worldPos.z + e), includeWater)
        val g = Vec3(gx, gy, gz)
        return if (g.lengthSq() > 1e-6f) g.normalized() else Vec3.UP
    }

    fun sampleMaterialAt(worldPos: Vec3): RbxMaterial {
        val gx = floor(worldPos.x / VOXEL_SIZE).toInt()
        val gy = floor(worldPos.y / VOXEL_SIZE).toInt()
        val gz = floor(worldPos.z / VOXEL_SIZE).toInt()
        return getMaterial(gx, gy, gz)
    }

    /**
     * Pushes a sphere out of solid smooth terrain voxels; returns separation vector or null.
     */
    fun collideSphere(center: Vec3, radius: Float): Vec3? {
        if (!hasVoxels) return null
        val occCenter = sampleOccupancySmooth(center, includeWater = false)
        // Signed distance approximation: occ 0.5 = surface, occ > 0.5 = inside solid
        val signedDist = (0.5f - occCenter) * VOXEL_SIZE
        val penetration = radius - signedDist
        if (penetration > 0f && (occCenter > 0.05f || nearbySolidExists(center, radius + VOXEL_SIZE))) {
            val n = sampleGradientNormal(center, includeWater = false)
            return n * penetration.coerceAtMost(radius * 1.5f)
        }
        return null
    }

    private fun nearbySolidExists(p: Vec3, r: Float): Boolean {
        val minGx = floor((p.x - r) / VOXEL_SIZE).toInt()
        val maxGx = floor((p.x + r) / VOXEL_SIZE).toInt()
        val minGy = floor((p.y - r) / VOXEL_SIZE).toInt()
        val maxGy = floor((p.y + r) / VOXEL_SIZE).toInt()
        val minGz = floor((p.z - r) / VOXEL_SIZE).toInt()
        val maxGz = floor((p.z + r) / VOXEL_SIZE).toInt()
        for (gy in minGy..maxGy) {
            for (gz in minGz..maxGz) {
                for (gx in minGx..maxGx) {
                    val m = getMaterial(gx, gy, gz)
                    if (m != RbxMaterial.Air && m != RbxMaterial.Water && getOccupancy(gx, gy, gz) >= 0.45f) {
                        return true
                    }
                }
            }
        }
        return false
    }

    data class TerrainRayHit(val position: Vec3, val normal: Vec3, val material: RbxMaterial, val distance: Float)

    fun raycast(origin: Vec3, dir: Vec3, maxDist: Float, ignoreWater: Boolean): TerrainRayHit? {
        if (!hasVoxels || maxDist <= 0.01f) return null
        val d = dir.normalized()
        val step = 1.25f
        var t = 0f
        var prevOcc = sampleOccupancySmooth(origin, !ignoreWater)
        while (t <= maxDist) {
            val cur = origin + d * t
            val occ = sampleOccupancySmooth(cur, !ignoreWater)
            if (occ >= 0.5f && prevOcc < 0.5f) {
                // Refine crossing with 6 binary search steps
                var lo = (t - step).coerceAtLeast(0f)
                var hi = t
                repeat(6) {
                    val mid = (lo + hi) * 0.5f
                    if (sampleOccupancySmooth(origin + d * mid, !ignoreWater) >= 0.5f) hi = mid else lo = mid
                }
                val hitDist = (lo + hi) * 0.5f
                val hitPos = origin + d * hitDist
                val norm = sampleGradientNormal(hitPos, !ignoreWater)
                val mat = sampleMaterialAt(hitPos - norm * (VOXEL_SIZE * 0.35f)).let {
                    if (it == RbxMaterial.Air) RbxMaterial.Grass else it
                }
                return TerrainRayHit(hitPos, norm, mat, hitDist)
            }
            prevOcc = occ
            t += step
        }
        return null
    }

    fun stepDirtyChunkMeshing(maxChunks: Int = 2): Int {
        if (chunks.isEmpty() || maxChunks <= 0) return 0
        var built = 0
        for ((key, chunk) in chunks) {
            if (built >= maxChunks) break
            if (chunk.nonAirCount <= 0 && !chunkHasNeighborSurface(chunk)) {
                chunk.dirty = false
                chunk.cachedMesh = null
                continue
            }
            if (chunk.dirty || chunk.cachedMesh == null) {
                chunk.cachedMesh = buildChunkSurfaceNets(key, chunk)
                chunk.dirty = false
                built++
            }
        }
        return built
    }

    fun getReadyChunkMeshesSnapshot(): List<TerrainChunkMesh> {
        if (chunks.isEmpty()) return emptyList()
        val list = ArrayList<TerrainChunkMesh>(chunks.size)
        for (chunk in chunks.values) {
            if (chunk.nonAirCount <= 0 && !chunkHasNeighborSurface(chunk)) continue
            val mesh = chunk.cachedMesh ?: continue
            if (mesh.solidIndices.isNotEmpty() || mesh.waterIndices.isNotEmpty()) {
                list.add(mesh)
            }
        }
        return list
    }

    fun getChunkMeshes(): List<TerrainChunkMesh> {
        if (chunks.isEmpty()) return emptyList()
        val list = ArrayList<TerrainChunkMesh>(chunks.size)
        for ((key, chunk) in chunks) {
            if (chunk.nonAirCount <= 0 && !chunkHasNeighborSurface(chunk)) continue
            if (chunk.dirty || chunk.cachedMesh == null) {
                chunk.cachedMesh = buildChunkSurfaceNets(key, chunk)
                chunk.dirty = false
            }
            chunk.cachedMesh?.let { mesh ->
                if (mesh.solidIndices.isNotEmpty() || mesh.waterIndices.isNotEmpty()) {
                    list.add(mesh)
                }
            }
        }
        return list
    }

    private fun chunkHasNeighborSurface(c: VoxelChunk): Boolean {
        return (chunks[packChunkKey(c.cx + 1, c.cy, c.cz)]?.nonAirCount ?: 0) > 0 ||
            (chunks[packChunkKey(c.cx, c.cy + 1, c.cz)]?.nonAirCount ?: 0) > 0 ||
            (chunks[packChunkKey(cx = c.cx, cy = c.cy, cz = c.cz + 1)]?.nonAirCount ?: 0) > 0
    }

    private fun buildChunkSurfaceNets(key: Long, chunk: VoxelChunk): TerrainChunkMesh {
        val baseGx = chunk.cx * CHUNK_DIM
        val baseGy = chunk.cy * CHUNK_DIM
        val baseGz = chunk.cz * CHUNK_DIM

        val solidMesh = buildSurfaceNetPass(baseGx, baseGy, baseGz, waterPass = false)
        val waterMesh = buildSurfaceNetPass(baseGx, baseGy, baseGz, waterPass = true)
        val center = Vec3(
            (baseGx + CHUNK_DIM * 0.5f) * VOXEL_SIZE,
            (baseGy + CHUNK_DIM * 0.5f) * VOXEL_SIZE,
            (baseGz + CHUNK_DIM * 0.5f) * VOXEL_SIZE
        )
        return TerrainChunkMesh(
            chunkKey = key,
            solidVertices = solidMesh.first,
            solidIndices = solidMesh.second,
            waterVertices = waterMesh.first,
            waterIndices = waterMesh.second,
            boundsCenter = center,
            boundsRadius = CHUNK_SIZE_STUDS * 0.9f
        )
    }

    private fun buildSurfaceNetPass(
        baseGx: Int,
        baseGy: Int,
        baseGz: Int,
        waterPass: Boolean
    ): Pair<FloatArray, IntArray> {
        val dim = CHUNK_DIM + 1 // extra 1-cell border so adjacent chunks stitch seamlessly
        val vertIndex = IntArray(dim * dim * dim) { -1 }
        val vertList = ArrayList<Float>(1024)
        val idxList = ArrayList<Int>(2048)

        fun cellIdx(lx: Int, ly: Int, lz: Int) = (ly * dim + lz) * dim + lx
        fun samplePassOcc(gx: Int, gy: Int, gz: Int): Float {
            val mat = getMaterial(gx, gy, gz)
            return if (waterPass) {
                if (mat == RbxMaterial.Water) getOccupancy(gx, gy, gz) else 0f
            } else {
                if (mat != RbxMaterial.Air && mat != RbxMaterial.Water) getOccupancy(gx, gy, gz) else 0f
            }
        }

        val corners = FloatArray(8)
        // Step 1: Create one smooth dual vertex per cube cell crossing iso = 0.5f
        for (ly in 0 until dim) {
            for (lz in 0 until dim) {
                for (lx in 0 until dim) {
                    val gx = baseGx + lx
                    val gy = baseGy + ly
                    val gz = baseGz + lz
                    var mask = 0
                    var sumX = 0f; var sumY = 0f; var sumZ = 0f; var edgeCrossings = 0
                    for (c in 0 until 8) {
                        val ox = c and 1
                        val oy = (c ushr 1) and 1
                        val oz = (c ushr 2) and 1
                        val v = samplePassOcc(gx + ox, gy + oy, gz + oz)
                        corners[c] = v
                        if (v >= 0.5f) mask = mask or (1 shl c)
                    }
                    if (mask == 0 || mask == 255) continue

                    for (e in 0 until 12) {
                        val c0 = CUBE_EDGES[e * 2]
                        val c1 = CUBE_EDGES[e * 2 + 1]
                        val v0 = corners[c0]
                        val v1 = corners[c1]
                        if ((v0 >= 0.5f) == (v1 >= 0.5f)) continue
                        val t = ((0.5f - v0) / (v1 - v0)).coerceIn(0f, 1f)
                        sumX += (c0 and 1) + ((c1 and 1) - (c0 and 1)) * t
                        sumY += ((c0 ushr 1) and 1) + (((c1 ushr 1) and 1) - ((c0 ushr 1) and 1)) * t
                        sumZ += ((c0 ushr 2) and 1) + (((c1 ushr 2) and 1) - ((c0 ushr 2) and 1)) * t
                        edgeCrossings++
                    }
                    if (edgeCrossings == 0) continue

                    val inv = 1f / edgeCrossings
                    val wx = (gx + sumX * inv) * VOXEL_SIZE
                    val wy = (gy + sumY * inv) * VOXEL_SIZE
                    val wz = (gz + sumZ * inv) * VOXEL_SIZE
                    val norm = sampleGradientNormal(Vec3(wx, wy, wz), includeWater = waterPass)
                    val mat = pickCellColorMaterial(gx, gy, gz, waterPass)
                    val col = materialColor(mat)

                    val vid = vertList.size / 11
                    vertIndex[cellIdx(lx, ly, lz)] = vid
                    vertList.add(wx); vertList.add(wy); vertList.add(wz)
                    vertList.add(norm.x); vertList.add(norm.y); vertList.add(norm.z)
                    vertList.add((wx + wz) * 0.08f); vertList.add((wy + wx) * 0.08f)
                    vertList.add(col.r); vertList.add(col.g); vertList.add(col.b)
                }
            }
        }

        // Step 2: Emit quads along edges with occupancy sign changes
        for (ly in 0..CHUNK_DIM) {
            for (lz in 0..CHUNK_DIM) {
                for (lx in 0..CHUNK_DIM) {
                    val gx = baseGx + lx
                    val gy = baseGy + ly
                    val gz = baseGz + lz
                    val o0 = samplePassOcc(gx, gy, gz) >= 0.5f

                    // X-axis shared edge along (gx..gx+1, gy, gz)
                    if (lx < CHUNK_DIM && ly > 0 && lz > 0) {
                        val oX = samplePassOcc(gx + 1, gy, gz) >= 0.5f
                        if (o0 != oX) {
                            emitQuad(
                                idxList,
                                vertIndex[cellIdx(lx, ly - 1, lz - 1)],
                                vertIndex[cellIdx(lx, ly, lz - 1)],
                                vertIndex[cellIdx(lx, ly, lz)],
                                vertIndex[cellIdx(lx, ly - 1, lz)],
                                flip = oX
                            )
                        }
                    }
                    // Y-axis shared edge
                    if (ly < CHUNK_DIM && lx > 0 && lz > 0) {
                        val oY = samplePassOcc(gx, gy + 1, gz) >= 0.5f
                        if (o0 != oY) {
                            emitQuad(
                                idxList,
                                vertIndex[cellIdx(lx - 1, ly, lz - 1)],
                                vertIndex[cellIdx(lx - 1, ly, lz)],
                                vertIndex[cellIdx(lx, ly, lz)],
                                vertIndex[cellIdx(lx, ly, lz - 1)],
                                flip = oY
                            )
                        }
                    }
                    // Z-axis shared edge
                    if (lz < CHUNK_DIM && lx > 0 && ly > 0) {
                        val oZ = samplePassOcc(gx, gy, gz + 1) >= 0.5f
                        if (o0 != oZ) {
                            emitQuad(
                                idxList,
                                vertIndex[cellIdx(lx - 1, ly - 1, lz)],
                                vertIndex[cellIdx(lx, ly - 1, lz)],
                                vertIndex[cellIdx(lx, ly, lz)],
                                vertIndex[cellIdx(lx - 1, ly, lz)],
                                flip = oZ
                            )
                        }
                    }
                }
            }
        }

        return vertList.toFloatArray() to idxList.toIntArray()
    }

    private fun pickCellColorMaterial(gx: Int, gy: Int, gz: Int, waterPass: Boolean): RbxMaterial {
        if (waterPass) return RbxMaterial.Water
        for (oy in 1 downTo 0) {
            for (oz in 0..1) {
                for (ox in 0..1) {
                    val m = getMaterial(gx + ox, gy + oy, gz + oz)
                    if (m != RbxMaterial.Air && m != RbxMaterial.Water && getOccupancy(gx + ox, gy + oy, gz + oz) >= 0.45f) {
                        return m
                    }
                }
            }
        }
        return RbxMaterial.Grass
    }

    private fun emitQuad(
        out: MutableList<Int>,
        v0: Int,
        v1: Int,
        v2: Int,
        v3: Int,
        flip: Boolean
    ) {
        if (v0 < 0 || v1 < 0 || v2 < 0 || v3 < 0) return
        if (!flip) {
            out.add(v0); out.add(v1); out.add(v2)
            out.add(v0); out.add(v2); out.add(v3)
        } else {
            out.add(v0); out.add(v2); out.add(v1)
            out.add(v0); out.add(v3); out.add(v2)
        }
    }

    private val CUBE_EDGES = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7,
        0, 2, 1, 3, 4, 6, 5, 7,
        0, 4, 1, 5, 2, 6, 3, 7
    )
}
