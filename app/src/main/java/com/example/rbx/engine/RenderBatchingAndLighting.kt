package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Batch key for hardware-instanced opaque drawing.
 * Supports untextured shapes, custom MeshParts/SpecialMeshes, textured/decal parts, and PBR SurfaceAppearances.
 */
data class InstanceBatchKey(
    val geometryKey: String,
    val shapeType: Int,
    val albedoTexId: String,
    val normalTexId: String,
    val roughnessTexId: String,
    val metalnessTexId: String,
    val decalFace: Int,
    val studsPerTileU: Float,
    val studsPerTileV: Float,
    val offsetStudsU: Float,
    val offsetStudsV: Float
)

data class ResolvedPartBatchInfo(
    val key: InstanceBatchKey,
    val lookupMeshId: String?,
    val isCustomMesh: Boolean
)

object OpaqueBatchClassifier {
    const val MIN_INSTANCE_GROUP_SIZE = 2

    fun shapeToShaderType(shape: PartShape): Int = when (shape) {
        PartShape.Ball -> 1
        PartShape.Cylinder -> 2
        else -> 0
    }

    fun resolveBatchInfo(
        part: RbxInstance,
        normalizeId: (String) -> String?,
        hasDecodedMesh: (String) -> Boolean
    ): ResolvedPartBatchInfo {
        val meshKey = part.resolveEffectiveMeshKey()
        var customLookupId: String? = null
        var isCustom = false
        if (meshKey != null) {
            val lookupId = if (meshKey.startsWith("url:")) {
                normalizeId(meshKey.removePrefix("url:"))
            } else {
                meshKey
            }
            if (lookupId != null && hasDecodedMesh(lookupId)) {
                customLookupId = lookupId
                isCustom = true
            }
        }
        val geometryKey = if (isCustom && customLookupId != null) {
            "mesh:$customLookupId"
        } else {
            "shape:${part.shape.name}"
        }
        val shapeType = if (isCustom) 0 else shapeToShaderType(part.shape)

        val texInfo = part.resolveEffectiveSurfaceTexInfo()
        val rawAlbedo = texInfo?.textureId ?: part.resolveEffectiveTextureId()
        val normAlbedo = if (rawAlbedo.isNotBlank()) normalizeId(rawAlbedo) ?: rawAlbedo else ""

        val pbr = part.resolveSurfaceAppearance()
        val normNormal = pbr?.normalMapId?.takeIf { it.isNotBlank() }?.let { normalizeId(it) ?: it } ?: ""
        val normRough = pbr?.roughnessMapId?.takeIf { it.isNotBlank() }?.let { normalizeId(it) ?: it } ?: ""
        val normMetal = pbr?.metalnessMapId?.takeIf { it.isNotBlank() }?.let { normalizeId(it) ?: it } ?: ""

        val key = InstanceBatchKey(
            geometryKey = geometryKey,
            shapeType = shapeType,
            albedoTexId = normAlbedo,
            normalTexId = normNormal,
            roughnessTexId = normRough,
            metalnessTexId = normMetal,
            decalFace = if (normAlbedo.isNotBlank()) (texInfo?.faceToken ?: -1) else -1,
            studsPerTileU = if (normAlbedo.isNotBlank()) (texInfo?.studsPerTileU ?: 0f) else 0f,
            studsPerTileV = if (normAlbedo.isNotBlank()) (texInfo?.studsPerTileV ?: 0f) else 0f,
            offsetStudsU = if (normAlbedo.isNotBlank()) (texInfo?.offsetStudsU ?: 0f) else 0f,
            offsetStudsV = if (normAlbedo.isNotBlank()) (texInfo?.offsetStudsV ?: 0f) else 0f
        )
        return ResolvedPartBatchInfo(key, customLookupId, isCustom)
    }

    /**
     * Pure-Kotlin batch grouping helper (used by tests & planner).
     * Separates parts into instanced groups (>= MIN_INSTANCE_GROUP_SIZE) vs single-draw nonBatchableParts.
     */
    fun planBatches(
        parts: List<RbxInstance>,
        selectedPartId: String? = null,
        highlightByPartId: Map<String, HighlightRenderInfo> = emptyMap(),
        hasVoxelTerrain: Boolean = false,
        normalizeId: (String) -> String?,
        hasDecodedMesh: (String) -> Boolean,
        hasUnionFallbackChildren: (String) -> Boolean
    ): Pair<Map<InstanceBatchKey, List<RbxInstance>>, List<RbxInstance>> {
        val grouped = LinkedHashMap<InstanceBatchKey, ArrayList<RbxInstance>>()
        val singles = ArrayList<RbxInstance>()

        for (i in parts.indices) {
            val part = parts[i]
            if (hasVoxelTerrain && part.name == "TerrainVoxel" && part.parent?.className == "Terrain") continue
            val isSpecial = part.isSpawnLocation ||
                part.id == selectedPartId ||
                highlightByPartId.containsKey(part.id) ||
                part.children.any { it.className == "Bone" }
            if (isSpecial) {
                singles.add(part)
                continue
            }
            if ((part.className == "UnionOperation" || part.className == "IntersectOperation") &&
                !hasDecodedMesh("csg:${part.id}") &&
                hasUnionFallbackChildren(part.id)
            ) {
                singles.add(part)
                continue
            }
            val info = resolveBatchInfo(part, normalizeId, hasDecodedMesh)
            grouped.getOrPut(info.key) { ArrayList(4) }.add(part)
        }

        val instanced = LinkedHashMap<InstanceBatchKey, List<RbxInstance>>()
        for ((k, list) in grouped) {
            if (list.size >= MIN_INSTANCE_GROUP_SIZE) {
                instanced[k] = list
            } else {
                singles.addAll(list)
            }
        }
        return instanced to singles
    }

    fun writeGlMatrixWithLocalOffset(
        cf: CFrame,
        ox: Float, oy: Float, oz: Float,
        sx: Float, sy: Float, sz: Float,
        out: FloatArray
    ) {
        out[0] = cf.r00 * sx
        out[1] = cf.r10 * sx
        out[2] = cf.r20 * sx
        out[3] = 0f

        out[4] = cf.r01 * sy
        out[5] = cf.r11 * sy
        out[6] = cf.r21 * sy
        out[7] = 0f

        out[8] = cf.r02 * sz
        out[9] = cf.r12 * sz
        out[10] = cf.r22 * sz
        out[11] = 0f

        out[12] = cf.position.x + cf.r00 * ox + cf.r01 * oy + cf.r02 * oz
        out[13] = cf.position.y + cf.r10 * ox + cf.r11 * oy + cf.r12 * oz
        out[14] = cf.position.z + cf.r20 * ox + cf.r21 * oy + cf.r22 * oz
        out[15] = 1f
    }
}

/**
 * Zero-allocation transparent part depth sorter using precomputed primitive FloatArray keys + IntArray index sorting.
 */
class TransparentPartSorter {
    private var distSqBuf = FloatArray(128)
    private var orderBuf = IntArray(128)
    private var sortedScratch = ArrayList<RbxInstance>(128)

    fun sortDescending(parts: ArrayList<RbxInstance>, camX: Float, camY: Float, camZ: Float) {
        val n = parts.size
        if (n <= 1) return

        if (distSqBuf.size < n) {
            val newCap = max(n, distSqBuf.size * 2)
            distSqBuf = FloatArray(newCap)
            orderBuf = IntArray(newCap)
        }

        for (i in 0 until n) {
            val p = parts[i].cframe.position
            val dx = p.x - camX
            val dy = p.y - camY
            val dz = p.z - camZ
            distSqBuf[i] = dx * dx + dy * dy + dz * dz
            orderBuf[i] = i
        }

        quickSortDesc(0, n - 1)

        sortedScratch.clear()
        if (sortedScratch.size < n) {
            sortedScratch.ensureCapacity(n)
        }
        for (i in 0 until n) {
            sortedScratch.add(parts[orderBuf[i]])
        }
        for (i in 0 until n) {
            parts[i] = sortedScratch[i]
        }
        sortedScratch.clear()
    }

    private fun quickSortDesc(low: Int, high: Int) {
        var lo = low
        var hi = high
        while (lo < hi) {
            if (hi - lo < 16) {
                for (i in lo + 1..hi) {
                    val idx = orderBuf[i]
                    val key = distSqBuf[idx]
                    var j = i - 1
                    while (j >= lo && distSqBuf[orderBuf[j]] < key) {
                        orderBuf[j + 1] = orderBuf[j]
                        j--
                    }
                    orderBuf[j + 1] = idx
                }
                return
            }
            val mid = (lo + hi) ushr 1
            val pivotIdx = orderBuf[mid]
            val pivot = distSqBuf[pivotIdx]
            var i = lo
            var j = hi
            while (i <= j) {
                while (distSqBuf[orderBuf[i]] > pivot) i++
                while (distSqBuf[orderBuf[j]] < pivot) j--
                if (i <= j) {
                    val tmp = orderBuf[i]
                    orderBuf[i] = orderBuf[j]
                    orderBuf[j] = tmp
                    i++
                    j--
                }
            }
            if (j - lo < hi - i) {
                if (lo < j) quickSortDesc(lo, j)
                lo = i
            } else {
                if (i < hi) quickSortDesc(i, hi)
                hi = j
            }
        }
    }
}

/**
 * Multi-region tiled lighting selector and GPU tile grid packer.
 * Allows up to MAX_SCENE_LIGHTS (32) active dynamic lights across the frame, selecting the top 8
 * nearest & brightest lights per 16x8 screen-space tile.
 */
class ScreenTileLightGrid {

    companion object {
        const val MAX_SCENE_LIGHTS = 32
        const val TILE_COLS = 16
        const val TILE_ROWS = 8
        const val MAX_LIGHTS_PER_TILE = 8
        const val TEX_WIDTH = TILE_COLS * 2 // 2 RGBA8 texels per tile = 8 indices
        const val TEX_HEIGHT = TILE_ROWS

        /**
         * Selects up to [maxLights] active scene lights across the visible frustum:
         * - First 4 slots prioritize lights nearest+brightest around [camTarget] (used for shadow atlas)
         * - Remaining slots cover brightest/closest visible lights across all frustum regions
         */
        fun selectSceneLights(
            candidates: List<DynamicLightSnapshot>,
            camPos: Vec3,
            camTarget: Vec3,
            maxLights: Int = MAX_SCENE_LIGHTS
        ): List<DynamicLightSnapshot> {
            val n = candidates.size
            if (n <= maxLights) {
                if (n <= 1) return candidates
                return candidates.sortedByDescending { lightScore(it, camTarget) }
            }
            val scored = ArrayList<Pair<DynamicLightSnapshot, Float>>(n)
            for (i in 0 until n) {
                val l = candidates[i]
                // Balance target proximity (for shadows) and camera visibility + brightness/range
                val targetDx = l.pos.x - camTarget.x
                val targetDy = l.pos.y - camTarget.y
                val targetDz = l.pos.z - camTarget.z
                val targetDistSq = targetDx * targetDx + targetDy * targetDy + targetDz * targetDz
                val camDx = l.pos.x - camPos.x
                val camDy = l.pos.y - camPos.y
                val camDz = l.pos.z - camPos.z
                val camDistSq = camDx * camDx + camDy * camDy + camDz * camDz
                val minDistSq = min(targetDistSq, camDistSq)
                val rangeWeight = (l.range.coerceAtLeast(4f) * 0.25f)
                val score = (l.brightness.coerceAtLeast(0.1f) * rangeWeight) / (minDistSq + 16f)
                scored.add(l to score)
            }
            scored.sortByDescending { it.second }
            val out = ArrayList<DynamicLightSnapshot>(maxLights)
            for (i in 0 until maxLights) {
                out.add(scored[i].first)
            }
            return out
        }

        private fun lightScore(l: DynamicLightSnapshot, focus: Vec3): Float {
            val dx = l.pos.x - focus.x
            val dy = l.pos.y - focus.y
            val dz = l.pos.z - focus.z
            val d2 = dx * dx + dy * dy + dz * dz
            return (l.brightness.coerceAtLeast(0.1f) * (l.range.coerceAtLeast(4f) * 0.25f)) / (d2 + 16f)
        }
    }

    private val tileLists = Array(TILE_COLS * TILE_ROWS) { IntArray(MAX_SCENE_LIGHTS) }
    private val tileScores = Array(TILE_COLS * TILE_ROWS) { FloatArray(MAX_SCENE_LIGHTS) }
    private val tileCounts = IntArray(TILE_COLS * TILE_ROWS)

    val pixelBytes = ByteArray(TEX_WIDTH * TEX_HEIGHT * 4)
    val pixelBuffer: ByteBuffer = ByteBuffer.allocateDirect(TEX_WIDTH * TEX_HEIGHT * 4)
        .order(ByteOrder.nativeOrder())

    // Reusable 8 corners clip coords: x,y,z,w for each corner
    private val cornersClip = FloatArray(8 * 4)
    private val edgeA = IntArray(12)
    private val edgeB = IntArray(12)

    init {
        val eA = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 0, 1, 2, 3)
        val eB = intArrayOf(1, 3, 0, 2, 5, 7, 4, 6, 4, 5, 6, 7)
        System.arraycopy(eA, 0, edgeA, 0, 12)
        System.arraycopy(eB, 0, edgeB, 0, 12)
    }

    fun build(
        lights: List<DynamicLightSnapshot>,
        viewProjMatrix: FloatArray,
        camPos: Vec3
    ) {
        val lightCount = min(lights.size, MAX_SCENE_LIGHTS)
        tileCounts.fill(0)
        pixelBytes.fill(0)

        for (li in 0 until lightCount) {
            val l = lights[li]
            val r = l.range.coerceAtLeast(0.5f)
            val dx = l.pos.x - camPos.x
            val dy = l.pos.y - camPos.y
            val dz = l.pos.z - camPos.z
            val camDistSq = dx * dx + dy * dy + dz * dz

            var minTx: Int
            var maxTx: Int
            var minTy: Int
            var maxTy: Int

            if (camDistSq <= r * r * 1.15f) {
                minTx = 0; maxTx = TILE_COLS - 1
                minTy = 0; maxTy = TILE_ROWS - 1
            } else {
                var inFrontCount = 0
                var cornerPtr = 0
                for (c in 0 until 8) {
                    val wx = l.pos.x + if ((c and 1) != 0) r else -r
                    val wy = l.pos.y + if ((c and 2) != 0) r else -r
                    val wz = l.pos.z + if ((c and 4) != 0) r else -r
                    val cx = viewProjMatrix[0] * wx + viewProjMatrix[4] * wy + viewProjMatrix[8] * wz + viewProjMatrix[12]
                    val cy = viewProjMatrix[1] * wx + viewProjMatrix[5] * wy + viewProjMatrix[9] * wz + viewProjMatrix[13]
                    val cz = viewProjMatrix[2] * wx + viewProjMatrix[6] * wy + viewProjMatrix[10] * wz + viewProjMatrix[14]
                    val cw = viewProjMatrix[3] * wx + viewProjMatrix[7] * wy + viewProjMatrix[11] * wz + viewProjMatrix[15]
                    cornersClip[cornerPtr++] = cx
                    cornersClip[cornerPtr++] = cy
                    cornersClip[cornerPtr++] = cz
                    cornersClip[cornerPtr++] = cw
                    if (cw > 0.05f) inFrontCount++
                }
                if (inFrontCount == 0) continue

                var minNdcX = Float.MAX_VALUE
                var maxNdcX = -Float.MAX_VALUE
                var minNdcY = Float.MAX_VALUE
                var maxNdcY = -Float.MAX_VALUE

                for (c in 0 until 8) {
                    val base = c * 4
                    val cw = cornersClip[base + 3]
                    if (cw > 0.05f) {
                        val invW = 1f / cw
                        val nx = cornersClip[base] * invW
                        val ny = cornersClip[base + 1] * invW
                        if (nx < minNdcX) minNdcX = nx
                        if (nx > maxNdcX) maxNdcX = nx
                        if (ny < minNdcY) minNdcY = ny
                        if (ny > maxNdcY) maxNdcY = ny
                    }
                }
                // Clip edges straddling near plane (w = 0.05f)
                if (inFrontCount < 8) {
                    for (e in 0 until 12) {
                        val ba = edgeA[e] * 4
                        val bb = edgeB[e] * 4
                        val wa = cornersClip[ba + 3]
                        val wb = cornersClip[bb + 3]
                        if ((wa > 0.05f) != (wb > 0.05f)) {
                            val t = (0.05f - wa) / (wb - wa)
                            val cx = cornersClip[ba] + (cornersClip[bb] - cornersClip[ba]) * t
                            val cy = cornersClip[ba + 1] + (cornersClip[bb + 1] - cornersClip[ba + 1]) * t
                            val nx = cx / 0.05f
                            val ny = cy / 0.05f
                            if (nx < minNdcX) minNdcX = nx
                            if (nx > maxNdcX) maxNdcX = nx
                            if (ny < minNdcY) minNdcY = ny
                            if (ny > maxNdcY) maxNdcY = ny
                        }
                    }
                }

                if (maxNdcX < -1f || minNdcX > 1f || maxNdcY < -1f || minNdcY > 1f) continue
                val uMin = ((minNdcX + 1f) * 0.5f).coerceIn(0f, 0.9999f)
                val uMax = ((maxNdcX + 1f) * 0.5f).coerceIn(0f, 0.9999f)
                val vMin = ((minNdcY + 1f) * 0.5f).coerceIn(0f, 0.9999f)
                val vMax = ((maxNdcY + 1f) * 0.5f).coerceIn(0f, 0.9999f)
                minTx = floor(uMin * TILE_COLS).toInt().coerceIn(0, TILE_COLS - 1)
                maxTx = floor(uMax * TILE_COLS).toInt().coerceIn(0, TILE_COLS - 1)
                minTy = floor(vMin * TILE_ROWS).toInt().coerceIn(0, TILE_ROWS - 1)
                maxTy = floor(vMax * TILE_ROWS).toInt().coerceIn(0, TILE_ROWS - 1)
            }

            // Score light priority inside overlapping tiles: brighter + larger range + closer to camera
            val score = (l.brightness.coerceAtLeast(0.1f) * (r * 0.5f)) / (sqrt(camDistSq) + 2f)

            for (ty in minTy..maxTy) {
                val rowOff = ty * TILE_COLS
                for (tx in minTx..maxTx) {
                    val tIdx = rowOff + tx
                    val cnt = tileCounts[tIdx]
                    if (cnt < MAX_SCENE_LIGHTS) {
                        tileLists[tIdx][cnt] = li
                        tileScores[tIdx][cnt] = score
                        tileCounts[tIdx] = cnt + 1
                    }
                }
            }
        }

        // Select top 8 lights per tile & pack into RGBA8 (lightIndex + 1, 0 = none)
        for (ty in 0 until TILE_ROWS) {
            for (tx in 0 until TILE_COLS) {
                val tIdx = ty * TILE_COLS + tx
                val cnt = tileCounts[tIdx]
                if (cnt == 0) continue

                val indices = tileLists[tIdx]
                val scores = tileScores[tIdx]
                val pickCount = min(cnt, MAX_LIGHTS_PER_TILE)
                // Partial selection sort top 8 in-place (zero allocations)
                for (k in 0 until pickCount) {
                    var bestPos = k
                    var bestScore = scores[k]
                    for (m in k + 1 until cnt) {
                        if (scores[m] > bestScore) {
                            bestScore = scores[m]
                            bestPos = m
                        }
                    }
                    if (bestPos != k) {
                        val ti = indices[k]; indices[k] = indices[bestPos]; indices[bestPos] = ti
                        val ts = scores[k]; scores[k] = scores[bestPos]; scores[bestPos] = ts
                    }
                    val texelX = tx * 2 + (k shr 2)
                    val channel = k and 3
                    val byteOff = (ty * TEX_WIDTH + texelX) * 4 + channel
                    pixelBytes[byteOff] = (indices[k] + 1).toByte()
                }
            }
        }

        pixelBuffer.clear()
        pixelBuffer.put(pixelBytes)
        pixelBuffer.flip()
    }

    /**
     * Reads back packed tile light indices [0..31] for a given tile (useful for CPU testing & verification).
     */
    fun getTileLightIndices(tx: Int, ty: Int): List<Int> {
        if (tx !in 0 until TILE_COLS || ty !in 0 until TILE_ROWS) return emptyList()
        val out = ArrayList<Int>(MAX_LIGHTS_PER_TILE)
        for (k in 0 until MAX_LIGHTS_PER_TILE) {
            val texelX = tx * 2 + (k shr 2)
            val channel = k and 3
            val v = pixelBytes[(ty * TEX_WIDTH + texelX) * 4 + channel].toInt() and 0xFF
            if (v == 0) break
            out.add(v - 1)
        }
        return out
    }
}
