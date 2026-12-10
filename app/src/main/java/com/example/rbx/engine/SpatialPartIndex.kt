package com.example.rbx.engine

import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import java.util.Collections
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Shared spatial acceleration structure (flat-array BVH over anchored static parts + dynamic part list)
 * and spatial static-batch chunk builder. Shared across rendering frustum culling, raycasts, and physics.
 *
 * Rebuilt lazily only when `place.staticPhysicsRevision` or `place.allParts.size` changes.
 */
class SpatialPartIndex {

    data class StaticRenderChunk(
        val chunkId: Int,
        val chunkKey: String,
        val revision: Int,
        val parts: List<RbxInstance>,
        val partIds: HashSet<String>,
        val boundsCenter: Vec3,
        val boundsRadius: Float
    )

    data class StaticChunkGeometry(
        val vertices: FloatArray,
        val indices: IntArray
    )

    @Volatile
    var lastStaticRevision: Int = -1
        private set

    @Volatile
    var lastPartCount: Int = -1
        private set

    @Volatile
    var lastVisualRevision: Int = -1
        private set

    var rebuildCount: Int = 0
        private set

    // Static anchored parts & flat primitive bounding arrays (zero allocation during traversal)
    @Volatile
    var staticParts: Array<RbxInstance> = emptyArray()
        private set
    @Volatile
    var dynamicParts: Array<RbxInstance> = emptyArray()
        private set
    @Volatile
    var partChunkIds: Map<String, Int> = emptyMap()
        private set
    @Volatile
    var staticChunks: List<StaticRenderChunk> = emptyList()
        private set

    private var staticCount = 0
    private var sMinX = FloatArray(0)
    private var sMinY = FloatArray(0)
    private var sMinZ = FloatArray(0)
    private var sMaxX = FloatArray(0)
    private var sMaxY = FloatArray(0)
    private var sMaxZ = FloatArray(0)
    private var sPosX = FloatArray(0)
    private var sPosY = FloatArray(0)
    private var sPosZ = FloatArray(0)
    private var sRadius = FloatArray(0)
    private var sTransparent = BooleanArray(0)

    // Flat BVH arrays
    private var perm = IntArray(0)
    private var nodeCount = 0
    private var nMinX = FloatArray(0)
    private var nMinY = FloatArray(0)
    private var nMinZ = FloatArray(0)
    private var nMaxX = FloatArray(0)
    private var nMaxY = FloatArray(0)
    private var nMaxZ = FloatArray(0)
    private var nMaxRadius = FloatArray(0)
    private var nLeft = IntArray(0)
    private var nRight = IntArray(0) // < 0 means leaf with count = -nRight

    private val lock = Any()
    private val traversalStackLocal = ThreadLocal.withInitial { IntArray(256) }
    private val movedStaticParts = LinkedHashSet<RbxInstance>()

    fun notifyStaticPartMoved(part: RbxInstance) {
        if (!part.anchored) return
        synchronized(lock) {
            movedStaticParts.add(part)
        }
    }

    fun ensureUpToDate(place: RbxPlace) {
        val rev = place.staticPhysicsRevision
        val count = place.allParts.size
        val visRev = place.staticVisualRevision
        if (rev == lastStaticRevision && count == lastPartCount && visRev == lastVisualRevision) {
            return
        }
        synchronized(lock) {
            val curRev = place.staticPhysicsRevision
            val curCount = place.allParts.size
            val curVisRev = place.staticVisualRevision
            if (curRev == lastStaticRevision && curCount == lastPartCount && curVisRev == lastVisualRevision) {
                return
            }
            if (curRev != lastStaticRevision || curCount != lastPartCount) {
                rebuildFromPlaceLocked(place, curRev, curCount, curVisRev)
            } else {
                // Only visual attributes (color/material/transparency) changed: update flags & chunks without re-sorting BVH
                updateVisualStateLocked(curVisRev, curRev)
            }
        }
    }

    private fun updateVisualStateLocked(visRev: Int, physRev: Int) {
        for (i in 0 until staticCount) {
            val p = staticParts[i]
            sTransparent[i] = p.transparency > 0.01f ||
                p.material == RbxMaterial.Glass ||
                p.material == RbxMaterial.ForceField
        }
        buildStaticChunksLocked(physRev, visRev)
        lastVisualRevision = visRev
    }

    private fun rebuildFromPlaceLocked(place: RbxPlace, rev: Int, partCountSnapshot: Int, visRev: Int) {
        movedStaticParts.clear()
        val snapshot = place.allParts.toList()
        val statics = ArrayList<RbxInstance>(snapshot.size)
        val dynamics = ArrayList<RbxInstance>(64)
        for (i in snapshot.indices) {
            val p = snapshot[i]
            if (p.anchored) statics.add(p) else dynamics.add(p)
        }

        val n = statics.size
        staticCount = n
        staticParts = statics.toTypedArray()
        dynamicParts = dynamics.toTypedArray()

        if (sMinX.size < n) {
            sMinX = FloatArray(n)
            sMinY = FloatArray(n)
            sMinZ = FloatArray(n)
            sMaxX = FloatArray(n)
            sMaxY = FloatArray(n)
            sMaxZ = FloatArray(n)
            sPosX = FloatArray(n)
            sPosY = FloatArray(n)
            sPosZ = FloatArray(n)
            sRadius = FloatArray(n)
            sTransparent = BooleanArray(n)
            perm = IntArray(n)
        }

        for (i in 0 until n) {
            val p = statics[i]
            val cf = p.cframe
            val pos = cf.position
            val hx = p.size.x * 0.5f
            val hy = p.size.y * 0.5f
            val hz = p.size.z * 0.5f
            val ex = abs(cf.r00) * hx + abs(cf.r01) * hy + abs(cf.r02) * hz + 0.001f
            val ey = abs(cf.r10) * hx + abs(cf.r11) * hy + abs(cf.r12) * hz + 0.001f
            val ez = abs(cf.r20) * hx + abs(cf.r21) * hy + abs(cf.r22) * hz + 0.001f
            sMinX[i] = pos.x - ex
            sMinY[i] = pos.y - ey
            sMinZ[i] = pos.z - ez
            sMaxX[i] = pos.x + ex
            sMaxY[i] = pos.y + ey
            sMaxZ[i] = pos.z + ez
            sPosX[i] = pos.x
            sPosY[i] = pos.y
            sPosZ[i] = pos.z
            sRadius[i] = p.cachedBoundingRadius
            sTransparent[i] = p.transparency > 0.01f ||
                p.material == RbxMaterial.Glass ||
                p.material == RbxMaterial.ForceField
            perm[i] = i
        }

        buildBvhLocked(n)
        buildStaticChunksLocked(rev, visRev)

        lastStaticRevision = rev
        lastPartCount = partCountSnapshot
        lastVisualRevision = visRev
        rebuildCount++
    }

    private fun ensureNodeCapacity(needed: Int) {
        if (nMinX.size >= needed) return
        val newCap = max(needed, max(64, nMinX.size * 2))
        nMinX = nMinX.copyOf(newCap)
        nMinY = nMinY.copyOf(newCap)
        nMinZ = nMinZ.copyOf(newCap)
        nMaxX = nMaxX.copyOf(newCap)
        nMaxY = nMaxY.copyOf(newCap)
        nMaxZ = nMaxZ.copyOf(newCap)
        nMaxRadius = nMaxRadius.copyOf(newCap)
        nLeft = nLeft.copyOf(newCap)
        nRight = nRight.copyOf(newCap)
    }

    private fun buildBvhLocked(n: Int) {
        if (n <= 0) {
            nodeCount = 0
            return
        }
        val maxNodes = max(16, (n / 3) * 2 + 16)
        ensureNodeCapacity(maxNodes)
        nodeCount = 1

        // Iterative build stack: (nodeIdx, start, end, depth) packed in 4-int stride
        var stackCap = 256
        var bStack = IntArray(stackCap * 4)
        var sp = 0
        bStack[0] = 0; bStack[1] = 0; bStack[2] = n; bStack[3] = 0
        sp = 1

        while (sp > 0) {
            sp--
            val base = sp * 4
            val nodeIdx = bStack[base]
            val start = bStack[base + 1]
            val end = bStack[base + 2]
            val depth = bStack[base + 3]

            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
            var cMinX = Float.MAX_VALUE; var cMinY = Float.MAX_VALUE; var cMinZ = Float.MAX_VALUE
            var cMaxX = -Float.MAX_VALUE; var cMaxY = -Float.MAX_VALUE; var cMaxZ = -Float.MAX_VALUE
            var maxRad = 0f

            for (i in start until end) {
                val pIdx = perm[i]
                if (sMinX[pIdx] < minX) minX = sMinX[pIdx]
                if (sMinY[pIdx] < minY) minY = sMinY[pIdx]
                if (sMinZ[pIdx] < minZ) minZ = sMinZ[pIdx]
                if (sMaxX[pIdx] > maxX) maxX = sMaxX[pIdx]
                if (sMaxY[pIdx] > maxY) maxY = sMaxY[pIdx]
                if (sMaxZ[pIdx] > maxZ) maxZ = sMaxZ[pIdx]
                val px = sPosX[pIdx]; val py = sPosY[pIdx]; val pz = sPosZ[pIdx]
                if (px < cMinX) cMinX = px
                if (py < cMinY) cMinY = py
                if (pz < cMinZ) cMinZ = pz
                if (px > cMaxX) cMaxX = px
                if (py > cMaxY) cMaxY = py
                if (pz > cMaxZ) cMaxZ = pz
                val r = sRadius[pIdx]
                if (r > maxRad) maxRad = r
            }

            nMinX[nodeIdx] = minX; nMinY[nodeIdx] = minY; nMinZ[nodeIdx] = minZ
            nMaxX[nodeIdx] = maxX; nMaxY[nodeIdx] = maxY; nMaxZ[nodeIdx] = maxZ
            nMaxRadius[nodeIdx] = maxRad

            val count = end - start
            if (count <= LEAF_SIZE || depth >= MAX_DEPTH) {
                nLeft[nodeIdx] = start
                nRight[nodeIdx] = -count
                continue
            }

            val spanX = cMaxX - cMinX
            val spanY = cMaxY - cMinY
            val spanZ = cMaxZ - cMinZ
            val axis = when {
                spanX >= spanY && spanX >= spanZ -> 0
                spanY >= spanZ -> 1
                else -> 2
            }
            val span = when (axis) {
                0 -> spanX
                1 -> spanY
                else -> spanZ
            }

            var mid: Int
            if (span > 1e-4f) {
                val splitVal = when (axis) {
                    0 -> (cMinX + cMaxX) * 0.5f
                    1 -> (cMinY + cMaxY) * 0.5f
                    else -> (cMinZ + cMaxZ) * 0.5f
                }
                var i = start
                var j = end - 1
                while (i <= j) {
                    val pIdx = perm[i]
                    val cVal = when (axis) {
                        0 -> sPosX[pIdx]
                        1 -> sPosY[pIdx]
                        else -> sPosZ[pIdx]
                    }
                    if (cVal < splitVal) {
                        i++
                    } else {
                        val tmp = perm[i]
                        perm[i] = perm[j]
                        perm[j] = tmp
                        j--
                    }
                }
                mid = i
                if (mid <= start || mid >= end) {
                    mid = (start + end) ushr 1
                }
            } else {
                mid = (start + end) ushr 1
            }

            ensureNodeCapacity(nodeCount + 2)
            val leftIdx = nodeCount++
            val rightIdx = nodeCount++
            nLeft[nodeIdx] = leftIdx
            nRight[nodeIdx] = rightIdx

            if (sp + 2 >= stackCap) {
                stackCap *= 2
                bStack = bStack.copyOf(stackCap * 4)
            }
            val rBase = sp * 4
            bStack[rBase] = rightIdx; bStack[rBase + 1] = mid; bStack[rBase + 2] = end; bStack[rBase + 3] = depth + 1
            sp++
            val lBase = sp * 4
            bStack[lBase] = leftIdx; bStack[lBase + 1] = start; bStack[lBase + 2] = mid; bStack[lBase + 3] = depth + 1
            sp++
        }
    }

    private fun buildStaticChunksLocked(physRev: Int, visRev: Int) {
        val chunkMap = LinkedHashMap<Long, ArrayList<RbxInstance>>()
        val invChunk = 1f / CHUNK_SIZE
        for (i in 0 until staticCount) {
            val part = staticParts[i]
            if (!isStaticBatchEligible(part)) continue
            val pos = part.cframe.position
            val cx = floor(pos.x * invChunk).toInt()
            val cy = floor(pos.y * invChunk).toInt()
            val cz = floor(pos.z * invChunk).toInt()
            val key = ((cx.toLong() and 0x1FFFFFL) shl 42) or
                ((cy.toLong() and 0x1FFFFFL) shl 21) or
                (cz.toLong() and 0x1FFFFFL)
            chunkMap.getOrPut(key) { ArrayList(16) }.add(part)
        }

        val combinedRev = physRev * 31 + visRev
        val chunks = ArrayList<StaticRenderChunk>(chunkMap.size)
        val idMap = HashMap<String, Int>(staticCount)
        var nextChunkId = 0

        for ((cellKey, list) in chunkMap) {
            if (list.size < MIN_CHUNK_PARTS) continue
            var offset = 0
            var subIdx = 0
            while (offset < list.size) {
                val end = min(offset + MAX_CHUNK_PARTS, list.size)
                if (end - offset < MIN_CHUNK_PARTS) break
                val subList = list.subList(offset, end)
                val cid = nextChunkId++
                val ids = HashSet<String>(subList.size * 2)
                var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
                var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
                for (k in subList.indices) {
                    val p = subList[k]
                    ids.add(p.id)
                    idMap[p.id] = cid
                    val pos = p.cframe.position
                    val r = p.cachedBoundingRadius
                    if (pos.x - r < minX) minX = pos.x - r
                    if (pos.y - r < minY) minY = pos.y - r
                    if (pos.z - r < minZ) minZ = pos.z - r
                    if (pos.x + r > maxX) maxX = pos.x + r
                    if (pos.y + r > maxY) maxY = pos.y + r
                    if (pos.z + r > maxZ) maxZ = pos.z + r
                }
                val bcX = (minX + maxX) * 0.5f
                val bcY = (minY + maxY) * 0.5f
                val bcZ = (minZ + maxZ) * 0.5f
                val dx = (maxX - minX) * 0.5f
                val dy = (maxY - minY) * 0.5f
                val dz = (maxZ - minZ) * 0.5f
                val br = sqrt(dx * dx + dy * dy + dz * dz)
                chunks.add(
                    StaticRenderChunk(
                        chunkId = cid,
                        chunkKey = "${cellKey}_$subIdx",
                        revision = combinedRev,
                        parts = ArrayList(subList),
                        partIds = ids,
                        boundsCenter = Vec3(bcX, bcY, bcZ),
                        boundsRadius = br
                    )
                )
                offset = end
                subIdx++
            }
        }
        staticChunks = Collections.unmodifiableList(chunks)
        partChunkIds = Collections.unmodifiableMap(idMap)
    }

    /**
     * Zero-allocation frustum culling across static BVH + dynamic parts.
     */
    fun queryFrustum(
        camX: Float, camY: Float, camZ: Float,
        fwdX: Float, fwdY: Float, fwdZ: Float,
        rightX: Float, rightY: Float, rightZ: Float,
        upX: Float, upY: Float, upZ: Float,
        tanHalfV: Float, tanHalfH: Float,
        secV: Float, secH: Float,
        baseFar: Float,
        outOpaque: ArrayList<RbxInstance>,
        outTransparent: ArrayList<RbxInstance>
    ) {
        val absFx = abs(fwdX); val absFy = abs(fwdY); val absFz = abs(fwdZ)
        val absRx = abs(rightX); val absRy = abs(rightY); val absRz = abs(rightZ)
        val absUx = abs(upX); val absUy = abs(upY); val absUz = abs(upZ)

        if (nodeCount > 0) {
            var stack = traversalStackLocal.get()!!
            var sp = 0
            stack[sp++] = 0

            while (sp > 0) {
                val nodeIdx = stack[--sp]
                val cx = (nMinX[nodeIdx] + nMaxX[nodeIdx]) * 0.5f
                val cy = (nMinY[nodeIdx] + nMaxY[nodeIdx]) * 0.5f
                val cz = (nMinZ[nodeIdx] + nMaxZ[nodeIdx]) * 0.5f
                val hx = (nMaxX[nodeIdx] - nMinX[nodeIdx]) * 0.5f
                val hy = (nMaxY[nodeIdx] - nMinY[nodeIdx]) * 0.5f
                val hz = (nMaxZ[nodeIdx] - nMinZ[nodeIdx]) * 0.5f

                val dx = cx - camX
                val dy = cy - camY
                val dz = cz - camZ
                val cZ = dx * fwdX + dy * fwdY + dz * fwdZ
                val rZ = hx * absFx + hy * absFy + hz * absFz
                val nodeMaxR = nMaxRadius[nodeIdx]
                if (cZ + rZ + nodeMaxR < 0.35f) continue

                val nodeMaxDist = min(2200f, max(baseFar, nodeMaxR * 12f))
                if (cZ - rZ - nodeMaxR > nodeMaxDist) continue

                val maxZPos = max(0f, cZ + rZ)
                val cX = dx * rightX + dy * rightY + dz * rightZ
                val rX = hx * absRx + hy * absRy + hz * absRz
                if (abs(cX) - rX > maxZPos * tanHalfH + nodeMaxR * secH) continue

                val cY = dx * upX + dy * upY + dz * upZ
                val rY = hx * absUx + hy * absUy + hz * absUz
                if (abs(cY) - rY > maxZPos * tanHalfV + nodeMaxR * secV) continue

                val rightChild = nRight[nodeIdx]
                if (rightChild < 0) {
                    val start = nLeft[nodeIdx]
                    val count = -rightChild
                    val end = start + count
                    for (i in start until end) {
                        val pIdx = perm[i]
                        val part = staticParts[pIdx]
                        if (part.transparency >= 0.995f) continue
                        val radius = sRadius[pIdx]
                        val px = sPosX[pIdx] - camX
                        val py = sPosY[pIdx] - camY
                        val pz = sPosZ[pIdx] - camZ
                        val zDepth = px * fwdX + py * fwdY + pz * fwdZ
                        if (zDepth + radius < 0.35f) continue
                        val maxDrawDist = min(2200f, max(baseFar, radius * 12f))
                        if (zDepth - radius > maxDrawDist) continue
                        if (zDepth > 220f && radius < zDepth * 0.0025f) continue
                        val zPos = max(0f, zDepth)
                        val xOff = abs(px * rightX + py * rightY + pz * rightZ)
                        if (xOff > zPos * tanHalfH + radius * secH) continue
                        val yOff = abs(px * upX + py * upY + pz * upZ)
                        if (yOff > zPos * tanHalfV + radius * secV) continue

                        if (sTransparent[pIdx]) outTransparent.add(part) else outOpaque.add(part)
                    }
                } else {
                    if (sp + 2 >= stack.size) {
                        stack = stack.copyOf(stack.size * 2)
                        traversalStackLocal.set(stack)
                    }
                    stack[sp++] = rightChild
                    stack[sp++] = nLeft[nodeIdx]
                }
            }
        }

        // Dynamic parts (not anchored; positions updated every frame)
        val dyn = dynamicParts
        for (i in dyn.indices) {
            val part = dyn[i]
            if (part.transparency >= 0.995f) continue
            val radius = part.cachedBoundingRadius
            val pos = part.cframe.position
            val px = pos.x - camX
            val py = pos.y - camY
            val pz = pos.z - camZ
            val zDepth = px * fwdX + py * fwdY + pz * fwdZ
            if (zDepth + radius < 0.35f) continue
            val maxDrawDist = min(2200f, max(baseFar, radius * 12f))
            if (zDepth - radius > maxDrawDist) continue
            if (zDepth > 220f && radius < zDepth * 0.0025f) continue
            val zPos = max(0f, zDepth)
            val xOff = abs(px * rightX + py * rightY + pz * rightZ)
            if (xOff > zPos * tanHalfH + radius * secH) continue
            val yOff = abs(px * upX + py * upY + pz * upZ)
            if (yOff > zPos * tanHalfV + radius * secV) continue

            val isTrans = part.transparency > 0.01f ||
                part.material == RbxMaterial.Glass ||
                part.material == RbxMaterial.ForceField
            if (isTrans) outTransparent.add(part) else outOpaque.add(part)
        }
    }

    /**
     * Queries static BVH parts whose world AABB overlaps [min..max]. Zero heap allocations in traversal.
     */
    fun queryStaticAabb(
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        outParts: ArrayList<RbxInstance>
    ) {
        if (nodeCount == 0) return
        var stack = traversalStackLocal.get()!!
        var sp = 0
        stack[sp++] = 0

        while (sp > 0) {
            val nodeIdx = stack[--sp]
            if (nMaxX[nodeIdx] < minX || nMinX[nodeIdx] > maxX ||
                nMaxY[nodeIdx] < minY || nMinY[nodeIdx] > maxY ||
                nMaxZ[nodeIdx] < minZ || nMinZ[nodeIdx] > maxZ
            ) {
                continue
            }
            val rightChild = nRight[nodeIdx]
            if (rightChild < 0) {
                val start = nLeft[nodeIdx]
                val end = start - rightChild
                for (i in start until end) {
                    val pIdx = perm[i]
                    if (sMaxX[pIdx] >= minX && sMinX[pIdx] <= maxX &&
                        sMaxY[pIdx] >= minY && sMinY[pIdx] <= maxY &&
                        sMaxZ[pIdx] >= minZ && sMinZ[pIdx] <= maxZ
                    ) {
                        outParts.add(staticParts[pIdx])
                    }
                }
            } else {
                if (sp + 2 >= stack.size) {
                    stack = stack.copyOf(stack.size * 2)
                    traversalStackLocal.set(stack)
                }
                stack[sp++] = rightChild
                stack[sp++] = nLeft[nodeIdx]
            }
        }

        if (movedStaticParts.isNotEmpty()) {
            synchronized(lock) {
                for (part in movedStaticParts) {
                    val cf = part.cframe
                    val pos = cf.position
                    val hx = part.size.x * 0.5f
                    val hy = part.size.y * 0.5f
                    val hz = part.size.z * 0.5f
                    val ex = abs(cf.r00) * hx + abs(cf.r01) * hy + abs(cf.r02) * hz + 0.001f
                    val ey = abs(cf.r10) * hx + abs(cf.r11) * hy + abs(cf.r12) * hz + 0.001f
                    val ez = abs(cf.r20) * hx + abs(cf.r21) * hy + abs(cf.r22) * hz + 0.001f
                    if (pos.x + ex >= minX && pos.x - ex <= maxX &&
                        pos.y + ey >= minY && pos.y - ey <= maxY &&
                        pos.z + ez >= minZ && pos.z - ez <= maxZ
                    ) {
                        var already = false
                        for (k in outParts.indices) {
                            if (outParts[k] === part) {
                                already = true
                                break
                            }
                        }
                        if (!already) outParts.add(part)
                    }
                }
            }
        }
    }

    /**
     * Queries both static BVH and dynamic parts overlapping [min..max] AABB.
     */
    fun queryAabb(
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        outParts: ArrayList<RbxInstance>
    ) {
        queryStaticAabb(minX, minY, minZ, maxX, maxY, maxZ, outParts)
        val dyn = dynamicParts
        for (i in dyn.indices) {
            val part = dyn[i]
            val cf = part.cframe
            val pos = cf.position
            val hx = part.size.x * 0.5f
            val hy = part.size.y * 0.5f
            val hz = part.size.z * 0.5f
            val ex = abs(cf.r00) * hx + abs(cf.r01) * hy + abs(cf.r02) * hz + 0.001f
            val ey = abs(cf.r10) * hx + abs(cf.r11) * hy + abs(cf.r12) * hz + 0.001f
            val ez = abs(cf.r20) * hx + abs(cf.r21) * hy + abs(cf.r22) * hz + 0.001f
            if (pos.x + ex >= minX && pos.x - ex <= maxX &&
                pos.y + ey >= minY && pos.y - ey <= maxY &&
                pos.z + ez >= minZ && pos.z - ez <= maxZ
            ) {
                outParts.add(part)
            }
        }
    }

    /**
     * Queries both static BVH and dynamic parts whose world AABB intersects ray [0..maxDist].
     */
    fun queryRay(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        maxDist: Float,
        outParts: ArrayList<RbxInstance>
    ) {
        val invDx = if (abs(dx) > 1e-8f) 1f / dx else Float.POSITIVE_INFINITY
        val invDy = if (abs(dy) > 1e-8f) 1f / dy else Float.POSITIVE_INFINITY
        val invDz = if (abs(dz) > 1e-8f) 1f / dz else Float.POSITIVE_INFINITY

        if (nodeCount > 0) {
            var stack = traversalStackLocal.get()!!
            var sp = 0
            stack[sp++] = 0

            while (sp > 0) {
                val nodeIdx = stack[--sp]
                if (!rayIntersectsAabb(
                        ox, oy, oz, dx, dy, dz, invDx, invDy, invDz, maxDist,
                        nMinX[nodeIdx], nMinY[nodeIdx], nMinZ[nodeIdx],
                        nMaxX[nodeIdx], nMaxY[nodeIdx], nMaxZ[nodeIdx]
                    )
                ) {
                    continue
                }
                val rightChild = nRight[nodeIdx]
                if (rightChild < 0) {
                    val start = nLeft[nodeIdx]
                    val end = start - rightChild
                    for (i in start until end) {
                        val pIdx = perm[i]
                        if (rayIntersectsAabb(
                                ox, oy, oz, dx, dy, dz, invDx, invDy, invDz, maxDist,
                                sMinX[pIdx], sMinY[pIdx], sMinZ[pIdx],
                                sMaxX[pIdx], sMaxY[pIdx], sMaxZ[pIdx]
                            )
                        ) {
                            outParts.add(staticParts[pIdx])
                        }
                    }
                } else {
                    if (sp + 2 >= stack.size) {
                        stack = stack.copyOf(stack.size * 2)
                        traversalStackLocal.set(stack)
                    }
                    stack[sp++] = rightChild
                    stack[sp++] = nLeft[nodeIdx]
                }
            }
        }

        val dyn = dynamicParts
        for (i in dyn.indices) {
            val part = dyn[i]
            val cf = part.cframe
            val pos = cf.position
            val hx = part.size.x * 0.5f
            val hy = part.size.y * 0.5f
            val hz = part.size.z * 0.5f
            val ex = abs(cf.r00) * hx + abs(cf.r01) * hy + abs(cf.r02) * hz + 0.001f
            val ey = abs(cf.r10) * hx + abs(cf.r11) * hy + abs(cf.r12) * hz + 0.001f
            val ez = abs(cf.r20) * hx + abs(cf.r21) * hy + abs(cf.r22) * hz + 0.001f
            if (rayIntersectsAabb(
                    ox, oy, oz, dx, dy, dz, invDx, invDy, invDz, maxDist,
                    pos.x - ex, pos.y - ey, pos.z - ez,
                    pos.x + ex, pos.y + ey, pos.z + ez
                )
            ) {
                outParts.add(part)
            }
        }
    }

    companion object {
        private const val LEAF_SIZE = 8
        private const val MAX_DEPTH = 40
        const val CHUNK_SIZE = 64f
        const val MIN_CHUNK_PARTS = 4
        const val MAX_CHUNK_PARTS = 150
        const val STATIC_VERTEX_FLOATS = 20

        fun isStaticBatchEligible(part: RbxInstance): Boolean {
            if (!part.anchored) return false
            if (part.isSpawnLocation) return false
            if (part.transparency > 0.01f ||
                part.material == RbxMaterial.Glass ||
                part.material == RbxMaterial.ForceField
            ) return false
            if (part.name == "TerrainVoxel" && part.parent?.className == "Terrain") return false
            if (part.shape != PartShape.Block &&
                part.shape != PartShape.Wedge &&
                part.shape != PartShape.CornerWedge
            ) return false
            if (part.resolveEffectiveMeshKey() != null) return false
            if (part.resolveEffectiveTextureId().isNotBlank()) return false
            if (part.resolveSurfaceAppearance() != null) return false
            for (c in part.children) {
                if (c.className == "Bone") return false
            }
            return true
        }

        private fun rayIntersectsAabb(
            ox: Float, oy: Float, oz: Float,
            dx: Float, dy: Float, dz: Float,
            invDx: Float, invDy: Float, invDz: Float,
            maxDist: Float,
            minX: Float, minY: Float, minZ: Float,
            maxX: Float, maxY: Float, maxZ: Float
        ): Boolean {
            var tMin = 0f
            var tMax = maxDist

            if (abs(dx) < 1e-8f) {
                if (ox < minX || ox > maxX) return false
            } else {
                val t1 = (minX - ox) * invDx
                val t2 = (maxX - ox) * invDx
                if (t1 < t2) {
                    if (t1 > tMin) tMin = t1
                    if (t2 < tMax) tMax = t2
                } else {
                    if (t2 > tMin) tMin = t2
                    if (t1 < tMax) tMax = t1
                }
                if (tMin > tMax) return false
            }

            if (abs(dy) < 1e-8f) {
                if (oy < minY || oy > maxY) return false
            } else {
                val t1 = (minY - oy) * invDy
                val t2 = (maxY - oy) * invDy
                if (t1 < t2) {
                    if (t1 > tMin) tMin = t1
                    if (t2 < tMax) tMax = t2
                } else {
                    if (t2 > tMin) tMin = t2
                    if (t1 < tMax) tMax = t1
                }
                if (tMin > tMax) return false
            }

            if (abs(dz) < 1e-8f) {
                if (oz < minZ || oz > maxZ) return false
            } else {
                val t1 = (minZ - oz) * invDz
                val t2 = (maxZ - oz) * invDz
                if (t1 < t2) {
                    if (t1 > tMin) tMin = t1
                    if (t2 < tMax) tMax = t2
                } else {
                    if (t2 > tMin) tMin = t2
                    if (t1 < tMax) tMax = t1
                }
                if (tMin > tMax) return false
            }

            return true
        }

        // Unit template vertex & index buffers matching MeshGenerator block/wedge/cornerwedge exactly
        private val BLOCK_TEMPLATE_VERTS: FloatArray
        private val BLOCK_TEMPLATE_INDICES: IntArray
        private val WEDGE_TEMPLATE_VERTS: FloatArray
        private val WEDGE_TEMPLATE_INDICES: IntArray
        private val CORNER_TEMPLATE_VERTS: FloatArray
        private val CORNER_TEMPLATE_INDICES: IntArray

        init {
            // Block (24 verts, 36 indices)
            val bVerts = ArrayList<Float>(24 * 9)
            val bIdx = ArrayList<Int>(36)
            fun bFace(
                x0: Float, y0: Float, z0: Float,
                x1: Float, y1: Float, z1: Float,
                x2: Float, y2: Float, z2: Float,
                x3: Float, y3: Float, z3: Float,
                nx: Float, ny: Float, nz: Float, flag: Float
            ) {
                val base = bVerts.size / 9
                bVerts.add(x0); bVerts.add(y0); bVerts.add(z0); bVerts.add(nx); bVerts.add(ny); bVerts.add(nz); bVerts.add(0f); bVerts.add(0f); bVerts.add(flag)
                bVerts.add(x1); bVerts.add(y1); bVerts.add(z1); bVerts.add(nx); bVerts.add(ny); bVerts.add(nz); bVerts.add(1f); bVerts.add(0f); bVerts.add(flag)
                bVerts.add(x2); bVerts.add(y2); bVerts.add(z2); bVerts.add(nx); bVerts.add(ny); bVerts.add(nz); bVerts.add(1f); bVerts.add(1f); bVerts.add(flag)
                bVerts.add(x3); bVerts.add(y3); bVerts.add(z3); bVerts.add(nx); bVerts.add(ny); bVerts.add(nz); bVerts.add(0f); bVerts.add(1f); bVerts.add(flag)
                bIdx.add(base); bIdx.add(base + 1); bIdx.add(base + 2)
                bIdx.add(base); bIdx.add(base + 2); bIdx.add(base + 3)
            }
            bFace(-0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0f, 1f, 0f, 1f)
            bFace(-0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0f, -1f, 0f, 2f)
            bFace(0.5f, -0.5f, -0.5f, -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0f, 0f, -1f, 3f)
            bFace(-0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f, 0f, 0f, 1f, 0f)
            bFace(0.5f, -0.5f, 0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f, 0.5f, 1f, 0f, 0f, 0f)
            bFace(-0.5f, -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f, -0.5f, -1f, 0f, 0f, 0f)
            BLOCK_TEMPLATE_VERTS = bVerts.toFloatArray()
            BLOCK_TEMPLATE_INDICES = bIdx.toIntArray()

            // Wedge
            val wVerts = ArrayList<Float>(18 * 9)
            val wIdx = ArrayList<Int>(24)
            val s = 1f / sqrt(2f)
            fun wQuad(
                ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float,
                cx: Float, cy: Float, cz: Float, dx: Float, dy: Float, dz: Float,
                nx: Float, ny: Float, nz: Float, flag: Float
            ) {
                val base = wVerts.size / 9
                wVerts.add(ax); wVerts.add(ay); wVerts.add(az); wVerts.add(nx); wVerts.add(ny); wVerts.add(nz); wVerts.add(0f); wVerts.add(0f); wVerts.add(flag)
                wVerts.add(bx); wVerts.add(by); wVerts.add(bz); wVerts.add(nx); wVerts.add(ny); wVerts.add(nz); wVerts.add(1f); wVerts.add(0f); wVerts.add(flag)
                wVerts.add(cx); wVerts.add(cy); wVerts.add(cz); wVerts.add(nx); wVerts.add(ny); wVerts.add(nz); wVerts.add(1f); wVerts.add(1f); wVerts.add(flag)
                wVerts.add(dx); wVerts.add(dy); wVerts.add(dz); wVerts.add(nx); wVerts.add(ny); wVerts.add(nz); wVerts.add(0f); wVerts.add(1f); wVerts.add(flag)
                wIdx.add(base); wIdx.add(base + 1); wIdx.add(base + 2)
                wIdx.add(base); wIdx.add(base + 2); wIdx.add(base + 3)
            }
            fun wTri(
                ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float,
                nx: Float, ny: Float, nz: Float
            ) {
                val base = wVerts.size / 9
                wVerts.add(ax); wVerts.add(ay); wVerts.add(az); wVerts.add(nx); wVerts.add(ny); wVerts.add(nz); wVerts.add(0f); wVerts.add(0f); wVerts.add(0f)
                wVerts.add(bx); wVerts.add(by); wVerts.add(bz); wVerts.add(nx); wVerts.add(ny); wVerts.add(nz); wVerts.add(1f); wVerts.add(0f); wVerts.add(0f)
                wVerts.add(cx); wVerts.add(cy); wVerts.add(cz); wVerts.add(nx); wVerts.add(ny); wVerts.add(nz); wVerts.add(1f); wVerts.add(1f); wVerts.add(0f)
                wIdx.add(base); wIdx.add(base + 1); wIdx.add(base + 2)
            }
            wQuad(-0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0f, -1f, 0f, 2f)
            wQuad(-0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f, 0f, 0f, 1f, 0f)
            wQuad(-0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f, 0f, s, -s, 0f)
            wTri(-0.5f, -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -1f, 0f, 0f)
            wTri(0.5f, -0.5f, 0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f, 1f, 0f, 0f)
            WEDGE_TEMPLATE_VERTS = wVerts.toFloatArray()
            WEDGE_TEMPLATE_INDICES = wIdx.toIntArray()

            // CornerWedge
            val cVerts = ArrayList<Float>(18 * 9)
            val cIdx = ArrayList<Int>(18)
            fun cTri(
                ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, cx: Float, cy: Float, cz: Float,
                nx: Float, ny: Float, nz: Float
            ) {
                val base = cVerts.size / 9
                cVerts.add(ax); cVerts.add(ay); cVerts.add(az); cVerts.add(nx); cVerts.add(ny); cVerts.add(nz); cVerts.add(0f); cVerts.add(0f); cVerts.add(0f)
                cVerts.add(bx); cVerts.add(by); cVerts.add(bz); cVerts.add(nx); cVerts.add(ny); cVerts.add(nz); cVerts.add(1f); cVerts.add(0f); cVerts.add(0f)
                cVerts.add(cx); cVerts.add(cy); cVerts.add(cz); cVerts.add(nx); cVerts.add(ny); cVerts.add(nz); cVerts.add(0.5f); cVerts.add(1f); cVerts.add(0f)
                cIdx.add(base); cIdx.add(base + 1); cIdx.add(base + 2)
            }
            cTri(-0.5f, -0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0f, -1f, 0f)
            cTri(-0.5f, -0.5f, -0.5f, 0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0f, -1f, 0f)
            cTri(0.5f, -0.5f, 0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 1f, 0f, 0f)
            cTri(0.5f, -0.5f, -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0f, 0f, -1f)
            cTri(-0.5f, -0.5f, -0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f, -0.5f, -s, s, 0f)
            cTri(-0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f, 0.5f, 0.5f, -0.5f, 0f, s, s)
            CORNER_TEMPLATE_VERTS = cVerts.toFloatArray()
            CORNER_TEMPLATE_INDICES = cIdx.toIntArray()
        }

        /**
         * Merges static Block/Wedge/CornerWedge parts into a single world-space vertex & index buffer.
         * Vertex layout (20 floats): pos(3), normal(3), uv(2), faceFlag(1), colorAlpha(4), matParams(4), partSize(3).
         */
        fun buildStaticChunkGeometry(parts: List<RbxInstance>): StaticChunkGeometry {
            var totalVerts = 0
            var totalIndices = 0
            for (i in parts.indices) {
                when (parts[i].shape) {
                    PartShape.Wedge -> { totalVerts += 18; totalIndices += 24 }
                    PartShape.CornerWedge -> { totalVerts += 18; totalIndices += 18 }
                    else -> { totalVerts += 24; totalIndices += 36 }
                }
            }
            val verts = FloatArray(totalVerts * STATIC_VERTEX_FLOATS)
            val indices = IntArray(totalIndices)

            var vCursor = 0
            var fPtr = 0
            var iPtr = 0

            for (pIdx in parts.indices) {
                val p = parts[pIdx]
                val tVerts: FloatArray
                val tIdx: IntArray
                when (p.shape) {
                    PartShape.Wedge -> {
                        tVerts = WEDGE_TEMPLATE_VERTS
                        tIdx = WEDGE_TEMPLATE_INDICES
                    }
                    PartShape.CornerWedge -> {
                        tVerts = CORNER_TEMPLATE_VERTS
                        tIdx = CORNER_TEMPLATE_INDICES
                    }
                    else -> {
                        tVerts = BLOCK_TEMPLATE_VERTS
                        tIdx = BLOCK_TEMPLATE_INDICES
                    }
                }
                val cf = p.cframe
                val pos = cf.position
                val sx = p.size.x; val sy = p.size.y; val sz = p.size.z
                val invSx = if (abs(sx) > 1e-4f) 1f / sx else 1f
                val invSy = if (abs(sy) > 1e-4f) 1f / sy else 1f
                val invSz = if (abs(sz) > 1e-4f) 1f / sz else 1f
                val cr = p.color.r; val cg = p.color.g; val cb = p.color.b
                val ca = (1f - p.transparency).coerceIn(0f, 1f)
                val matId = p.material.shaderId.toFloat()
                val topSurf = p.topSurface.token.toFloat()
                val botSurf = p.bottomSurface.token.toFloat()
                val refl = p.reflectance

                val vCount = tVerts.size / 9
                for (k in 0 until vCount) {
                    val sOff = k * 9
                    val lx = tVerts[sOff] * sx
                    val ly = tVerts[sOff + 1] * sy
                    val lz = tVerts[sOff + 2] * sz
                    verts[fPtr++] = cf.r00 * lx + cf.r01 * ly + cf.r02 * lz + pos.x
                    verts[fPtr++] = cf.r10 * lx + cf.r11 * ly + cf.r12 * lz + pos.y
                    verts[fPtr++] = cf.r20 * lx + cf.r21 * ly + cf.r22 * lz + pos.z

                    // Non-uniform scale inverse-transpose normal in world space
                    val lnx = tVerts[sOff + 3] * invSx
                    val lny = tVerts[sOff + 4] * invSy
                    val lnz = tVerts[sOff + 5] * invSz
                    var wnx = cf.r00 * lnx + cf.r01 * lny + cf.r02 * lnz
                    var wny = cf.r10 * lnx + cf.r11 * lny + cf.r12 * lnz
                    var wnz = cf.r20 * lnx + cf.r21 * lny + cf.r22 * lnz
                    val nLen = sqrt(wnx * wnx + wny * wny + wnz * wnz)
                    if (nLen > 1e-5f) {
                        val invN = 1f / nLen
                        wnx *= invN; wny *= invN; wnz *= invN
                    }
                    verts[fPtr++] = wnx
                    verts[fPtr++] = wny
                    verts[fPtr++] = wnz

                    verts[fPtr++] = tVerts[sOff + 6]
                    verts[fPtr++] = tVerts[sOff + 7]
                    verts[fPtr++] = tVerts[sOff + 8]

                    verts[fPtr++] = cr; verts[fPtr++] = cg; verts[fPtr++] = cb; verts[fPtr++] = ca
                    verts[fPtr++] = matId; verts[fPtr++] = topSurf; verts[fPtr++] = botSurf; verts[fPtr++] = refl
                    verts[fPtr++] = sx; verts[fPtr++] = sy; verts[fPtr++] = sz
                }

                for (k in tIdx.indices) {
                    indices[iPtr++] = vCursor + tIdx[k]
                }
                vCursor += vCount
            }
            return StaticChunkGeometry(verts, indices)
        }
    }
}
