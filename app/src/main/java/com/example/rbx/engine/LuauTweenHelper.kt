package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.EasingDirection
import com.example.rbx.model.EasingStyle
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DracoAndCsgDecoder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class RaycastResult(
    val instance: RbxInstance,
    val position: Vec3,
    val normal: Vec3,
    val distance: Float,
    val material: RbxMaterial
)

object LuauTweenHelper {

    fun applyEasing(alpha: Float, style: EasingStyle, direction: EasingDirection): Float {
        val t = alpha.coerceIn(0f, 1f)
        return when (direction) {
            EasingDirection.In -> easeIn(t, style)
            EasingDirection.Out -> 1f - easeIn(1f - t, style)
            EasingDirection.InOut -> if (t < 0.5f) {
                0.5f * easeIn(t * 2f, style)
            } else {
                1f - 0.5f * easeIn((1f - t) * 2f, style)
            }
        }
    }

    private fun easeIn(t: Float, style: EasingStyle): Float = when (style) {
        EasingStyle.Linear -> t
        EasingStyle.Sine -> 1f - cos(t * (PI.toFloat() * 0.5f))
        EasingStyle.Quad -> t * t
        EasingStyle.Cubic -> t * t * t
        EasingStyle.Quart -> t * t * t * t
        EasingStyle.Quint -> t * t * t * t * t
        EasingStyle.Exponential -> if (t <= 0f) 0f else 2f.pow(10f * t - 10f)
        EasingStyle.Circular -> 1f - sqrt((1f - t * t).coerceAtLeast(0f))
        EasingStyle.Back -> {
            val c1 = 1.70158f
            val c3 = c1 + 1f
            c3 * t * t * t - c1 * t * t
        }
        EasingStyle.Elastic -> when {
            t <= 0f -> 0f
            t >= 1f -> 1f
            else -> {
                val c4 = (2f * PI.toFloat()) / 3f
                -(2f.pow(10f * t - 10f)) * sin((t * 10f - 10.75f) * c4)
            }
        }
        EasingStyle.Bounce -> 1f - bounceOut(1f - t)
    }

    private fun bounceOut(x: Float): Float {
        val n1 = 7.5625f
        val d1 = 2.75f
        return when {
            x < 1f / d1 -> n1 * x * x
            x < 2f / d1 -> {
                val t = x - 1.5f / d1
                n1 * t * t + 0.75f
            }
            x < 2.5f / d1 -> {
                val t = x - 2.25f / d1
                n1 * t * t + 0.9375f
            }
            else -> {
                val t = x - 2.625f / d1
                n1 * t * t + 0.984375f
            }
        }
    }

    fun lerpVec3(a: Vec3, b: Vec3, t: Float): Vec3 = Vec3(
        a.x + (b.x - a.x) * t,
        a.y + (b.y - a.y) * t,
        a.z + (b.z - a.z) * t
    )

    fun lerpColor3(a: Color3, b: Color3, t: Float): Color3 = Color3(
        (a.r + (b.r - a.r) * t).coerceIn(0f, 1f),
        (a.g + (b.g - a.g) * t).coerceIn(0f, 1f),
        (a.b + (b.b - a.b) * t).coerceIn(0f, 1f)
    )

    fun lerpUDim2(a: UDim2, b: UDim2, t: Float): UDim2 = UDim2(
        xScale = a.xScale + (b.xScale - a.xScale) * t,
        xOffset = (a.xOffset + (b.xOffset - a.xOffset) * t).toInt(),
        yScale = a.yScale + (b.yScale - a.yScale) * t,
        yOffset = (a.yOffset + (b.yOffset - a.yOffset) * t).toInt()
    )

    fun lerpCFrame(a: CFrame, b: CFrame, t: Float): CFrame {
        val pos = lerpVec3(a.position, b.position, t)
        val right = lerpVec3(a.rightVector, b.rightVector, t).normalized().let {
            if (it.lengthSq() < 1e-4f) b.rightVector else it
        }
        val upHint = lerpVec3(a.upVector, b.upVector, t).normalized().let {
            if (it.lengthSq() < 1e-4f) b.upVector else it
        }
        val fwd = right.cross(upHint).normalized().let {
            if (it.lengthSq() < 1e-4f) -b.lookVector else it
        }
        val up = fwd.cross(right).normalized()
        return CFrame(
            position = pos,
            r00 = right.x, r01 = up.x, r02 = fwd.x,
            r10 = right.y, r11 = up.y, r12 = fwd.y,
            r20 = right.z, r21 = up.z, r22 = fwd.z
        )
    }

    private fun raycastPartLocal(localOrigin: Vec3, localDir: Vec3, part: RbxInstance): Pair<Float, Vec3>? {
        if (part.className == "UnionOperation" || part.className == "IntersectOperation") {
            val hulls = part.resolvePhysicsHulls()
            if (hulls.isNotEmpty()) {
                val hullHit = DracoAndCsgDecoder.raycastConvexHullsLocal(localOrigin, localDir, hulls, Float.MAX_VALUE)
                if (hullHit != null) return hullHit
                return null
            }
        }
        val half = Vec3(
            (part.size.x * 0.5f).coerceAtLeast(0.01f),
            (part.size.y * 0.5f).coerceAtLeast(0.01f),
            (part.size.z * 0.5f).coerceAtLeast(0.01f)
        )
        return when (part.shape) {
            PartShape.Ball -> {
                val ox = localOrigin.x / half.x
                val oy = localOrigin.y / half.y
                val oz = localOrigin.z / half.z
                val dx = localDir.x / half.x
                val dy = localDir.y / half.y
                val dz = localDir.z / half.z
                val a = dx * dx + dy * dy + dz * dz
                if (a < 1e-8f) return null
                val b = ox * dx + oy * dy + oz * dz
                val c = ox * ox + oy * oy + oz * oz - 1f
                val disc = b * b - a * c
                if (disc < 0f) return null
                val sq = sqrt(disc)
                var t = (-b - sq) / a
                if (t < 0f) t = (-b + sq) / a
                if (t < 0f) return null
                val hit = localOrigin + localDir * t
                val n = Vec3(
                    hit.x / (half.x * half.x),
                    hit.y / (half.y * half.y),
                    hit.z / (half.z * half.z)
                ).normalized()
                t to (if (n.lengthSq() > 1e-4f) n else Vec3.UP)
            }
            PartShape.Cylinder -> {
                val r = min(half.y, half.z)
                var bestT = Float.MAX_VALUE
                var bestNormal: Vec3? = null

                val a = localDir.y * localDir.y + localDir.z * localDir.z
                val b = localOrigin.y * localDir.y + localOrigin.z * localDir.z
                val c = localOrigin.y * localOrigin.y + localOrigin.z * localOrigin.z - r * r
                if (a > 1e-7f) {
                    val disc = b * b - a * c
                    if (disc >= 0f) {
                        val sq = sqrt(disc)
                        for (tCand in floatArrayOf((-b - sq) / a, (-b + sq) / a)) {
                            if (tCand >= 0f && tCand < bestT) {
                                val hx = localOrigin.x + localDir.x * tCand
                                if (abs(hx) <= half.x + 1e-4f) {
                                    val hy = localOrigin.y + localDir.y * tCand
                                    val hz = localOrigin.z + localDir.z * tCand
                                    bestT = tCand
                                    bestNormal = Vec3(0f, hy, hz).normalized()
                                }
                            }
                        }
                    }
                }
                if (abs(localDir.x) > 1e-6f) {
                    for (sign in floatArrayOf(-1f, 1f)) {
                        val tCap = (sign * half.x - localOrigin.x) / localDir.x
                        if (tCap >= 0f && tCap < bestT) {
                            val hy = localOrigin.y + localDir.y * tCap
                            val hz = localOrigin.z + localDir.z * tCap
                            if (hy * hy + hz * hz <= r * r + 1e-4f) {
                                bestT = tCap
                                bestNormal = Vec3(sign, 0f, 0f)
                            }
                        }
                    }
                }
                if (bestNormal != null) bestT to bestNormal else null
            }
            PartShape.Wedge -> {
                val slopeN = Vec3(0f, part.size.z, -part.size.y).normalized()
                val planes = arrayOf(
                    Vec3(1f, 0f, 0f) to half.x,
                    Vec3(-1f, 0f, 0f) to half.x,
                    Vec3(0f, -1f, 0f) to half.y,
                    Vec3(0f, 0f, 1f) to half.z,
                    slopeN to 0f
                )
                var tMin = 0f
                var tMax = Float.MAX_VALUE
                var enterNormal: Vec3? = null
                for ((n, d) in planes) {
                    val num = d - n.dot(localOrigin)
                    val den = n.dot(localDir)
                    if (abs(den) < 1e-6f) {
                        if (num < 0f) return null
                    } else {
                        val t = num / den
                        if (den < 0f) {
                            if (t > tMin) {
                                tMin = t
                                enterNormal = n
                            }
                        } else {
                            if (t < tMax) tMax = t
                        }
                        if (tMin > tMax) return null
                    }
                }
                val n = enterNormal ?: slopeN
                tMin to n
            }
            else -> {
                val dist = Math3D.rayIntersectsObb(Math3D.Ray(localOrigin, localDir), CFrame.IDENTITY, part.size) ?: return null
                val hitLocal = localOrigin + localDir * dist
                val dx = abs(abs(hitLocal.x) - half.x)
                val dy = abs(abs(hitLocal.y) - half.y)
                val dz = abs(abs(hitLocal.z) - half.z)
                val localNormal = when {
                    dy <= dx && dy <= dz -> Vec3(0f, if (hitLocal.y >= 0f) 1f else -1f, 0f)
                    dx <= dz -> Vec3(if (hitLocal.x >= 0f) 1f else -1f, 0f, 0f)
                    else -> Vec3(0f, 0f, if (hitLocal.z >= 0f) 1f else -1f)
                }
                dist to localNormal
            }
        }
    }

    private fun shouldQueryPart(
        place: RbxPlace,
        part: RbxInstance,
        filterList: List<RbxInstance>,
        isInclude: Boolean,
        collisionGroup: String
    ): Boolean {
        if (!part.isBasePart) return false
        if (part.name == "TerrainVoxel" && part.parent?.className == "Terrain" && place.terrainVoxelEngine.hasVoxels) {
            return false
        }
        if (!part.canQuery && !isInclude) return false
        if (!place.areCollisionGroupsCollidable(collisionGroup, part.collisionGroup)) return false
        val matchedFilter = filterList.any { f -> isSelfOrDescendant(part, f) }
        if (isInclude && !matchedFilter) return false
        if (!isInclude && matchedFilter) return false
        return true
    }

    private val rayQueryScratch = ThreadLocal.withInitial { ArrayList<RbxInstance>(64) }

    fun raycast(
        place: RbxPlace,
        origin: Vec3,
        direction: Vec3,
        filterList: List<RbxInstance> = emptyList(),
        isInclude: Boolean = false,
        collisionGroup: String = "Default"
    ): RaycastResult? {
        val maxDist = direction.length()
        if (maxDist <= 1e-4f) return null
        val dirNorm = direction / maxDist

        var bestDist = maxDist
        var bestPart: RbxInstance? = null
        var bestLocalNormal = Vec3.UP

        place.spatialIndex.ensureUpToDate(place)
        val candidates = rayQueryScratch.get()!!
        candidates.clear()
        place.spatialIndex.queryRay(origin.x, origin.y, origin.z, dirNorm.x, dirNorm.y, dirNorm.z, maxDist, candidates)

        for (i in candidates.indices) {
            val part = candidates[i]
            if (!shouldQueryPart(place, part, filterList, isInclude, collisionGroup)) continue

            val localOrigin = part.cframe.pointToObjectSpace(origin)
            val localDir = part.cframe.vectorToObjectSpace(dirNorm)
            val (d, ln) = raycastPartLocal(localOrigin, localDir, part) ?: continue
            if (d in 0f..bestDist) {
                bestDist = d
                bestPart = part
                bestLocalNormal = ln
            }
        }
        candidates.clear()

        // Check smooth voxel Terrain unless filtered out
        val terrainInst = place.workspace.findFirstChildOfClass("Terrain")
        val terrainIncluded = terrainInst != null &&
            (!isInclude || filterList.any { isSelfOrDescendant(terrainInst, it) }) &&
            (isInclude || !filterList.any { isSelfOrDescendant(terrainInst, it) }) &&
            place.areCollisionGroupsCollidable(collisionGroup, terrainInst.collisionGroup)
        var terrainHit: TerrainVoxelEngine.TerrainRayHit? = null
        if (terrainIncluded && place.terrainVoxelEngine.hasVoxels) {
            val tHit = place.terrainVoxelEngine.raycast(origin, dirNorm, bestDist, ignoreWater = true)
            if (tHit != null && tHit.distance < bestDist) {
                bestDist = tHit.distance
                terrainHit = tHit
            }
        }

        if (terrainHit != null && terrainInst != null) {
            return RaycastResult(
                instance = terrainInst,
                position = terrainHit.position,
                normal = terrainHit.normal,
                distance = terrainHit.distance,
                material = terrainHit.material
            )
        }

        val hit = bestPart ?: return null
        val hitWorld = origin + dirNorm * bestDist
        val worldNormal = hit.cframe.vectorToWorldSpace(bestLocalNormal).normalized()

        return RaycastResult(
            instance = hit,
            position = hitWorld,
            normal = worldNormal,
            distance = bestDist,
            material = hit.material
        )
    }

    fun spherecast(
        place: RbxPlace,
        origin: Vec3,
        radius: Float,
        direction: Vec3,
        filterList: List<RbxInstance> = emptyList(),
        isInclude: Boolean = false,
        collisionGroup: String = "Default"
    ): RaycastResult? {
        val r = radius.coerceAtLeast(0.01f)
        val maxDist = direction.length()
        if (maxDist <= 1e-4f) return null
        val dirNorm = direction / maxDist

        var bestDist = maxDist
        var bestPart: RbxInstance? = null
        var bestWorldNormal = Vec3.UP
        var bestContactPos = origin

        val endX = origin.x + direction.x
        val endY = origin.y + direction.y
        val endZ = origin.z + direction.z
        place.spatialIndex.ensureUpToDate(place)
        val candidates = rayQueryScratch.get()!!
        candidates.clear()
        place.spatialIndex.queryAabb(
            min(origin.x, endX) - r,
            min(origin.y, endY) - r,
            min(origin.z, endZ) - r,
            kotlin.math.max(origin.x, endX) + r,
            kotlin.math.max(origin.y, endY) + r,
            kotlin.math.max(origin.z, endZ) + r,
            candidates
        )

        for (i in candidates.indices) {
            val part = candidates[i]
            if (!shouldQueryPart(place, part, filterList, isInclude, collisionGroup)) continue

            val localOrigin = part.cframe.pointToObjectSpace(origin)
            val localDir = part.cframe.vectorToObjectSpace(dirNorm)
            val inflatedSize = part.size + Vec3(r * 2f, r * 2f, r * 2f)
            val approxDist = Math3D.rayIntersectsObb(
                Math3D.Ray(localOrigin, localDir),
                CFrame.IDENTITY,
                inflatedSize
            ) ?: continue
            if (approxDist > bestDist) continue

            val half = part.size * 0.5f
            fun overlapsAt(d: Float): Vec3? {
                val p = localOrigin + localDir * d
                val cx = p.x.coerceIn(-half.x, half.x)
                val cy = p.y.coerceIn(-half.y, half.y)
                val cz = p.z.coerceIn(-half.z, half.z)
                val closest = Vec3(cx, cy, cz)
                val diff = p - closest
                return if (diff.lengthSq() <= r * r + 1e-4f) closest else null
            }

            // Refine exact entry t between 0 and maxDist
            var lo = (approxDist - r).coerceAtLeast(0f)
            val hiSearch = min(maxDist, approxDist + r * 2f + 0.5f)
            var hitDist: Float? = null
            var hitLocalClosest: Vec3? = null
            val probeSteps = 12
            for (s in 0..probeSteps) {
                val cand = lo + (hiSearch - lo) * (s.toFloat() / probeSteps)
                val cl = overlapsAt(cand)
                if (cl != null) {
                    var a = (cand - (hiSearch - lo) / probeSteps).coerceAtLeast(0f)
                    var b = cand
                    var bestCl = cl
                    repeat(10) {
                        val mid = (a + b) * 0.5f
                        val mcl = overlapsAt(mid)
                        if (mcl != null) {
                            b = mid
                            bestCl = mcl
                        } else {
                            a = mid
                        }
                    }
                    hitDist = b
                    hitLocalClosest = bestCl
                    break
                }
            }

            if (hitDist != null && hitLocalClosest != null && hitDist in 0f..bestDist) {
                bestDist = hitDist
                bestPart = part
                val sphereCenterLocal = localOrigin + localDir * hitDist
                val localNormal = (sphereCenterLocal - hitLocalClosest).let {
                    if (it.lengthSq() > 1e-6f) it.normalized() else -localDir.normalized()
                }
                bestWorldNormal = part.cframe.vectorToWorldSpace(localNormal).normalized()
                bestContactPos = part.cframe.pointToWorldSpace(hitLocalClosest)
            }
        }
        candidates.clear()

        val hit = bestPart ?: return null
        return RaycastResult(
            instance = hit,
            position = bestContactPos,
            normal = bestWorldNormal,
            distance = bestDist,
            material = hit.material
        )
    }

    fun blockcast(
        place: RbxPlace,
        cframe: CFrame,
        size: Vec3,
        direction: Vec3,
        filterList: List<RbxInstance> = emptyList(),
        isInclude: Boolean = false,
        collisionGroup: String = "Default"
    ): RaycastResult? {
        val maxDist = direction.length()
        if (maxDist <= 1e-4f) return null
        val dirNorm = direction / maxDist

        var bestT = 1.0f
        var bestPart: RbxInstance? = null
        var bestNormal = -dirNorm

        val pad = size.length() * 0.5f
        val endX = cframe.position.x + direction.x
        val endY = cframe.position.y + direction.y
        val endZ = cframe.position.z + direction.z
        place.spatialIndex.ensureUpToDate(place)
        val candidates = rayQueryScratch.get()!!
        candidates.clear()
        place.spatialIndex.queryAabb(
            min(cframe.position.x, endX) - pad,
            min(cframe.position.y, endY) - pad,
            min(cframe.position.z, endZ) - pad,
            kotlin.math.max(cframe.position.x, endX) + pad,
            kotlin.math.max(cframe.position.y, endY) + pad,
            kotlin.math.max(cframe.position.z, endZ) + pad,
            candidates
        )

        for (i in candidates.indices) {
            val part = candidates[i]
            if (!shouldQueryPart(place, part, filterList, isInclude, collisionGroup)) continue

            val hit = sweepObbVsObb(cframe, size, direction, part.cframe, part.size) ?: continue
            if (hit.first in 0f..bestT) {
                bestT = hit.first
                bestPart = part
                bestNormal = hit.second
            }
        }
        candidates.clear()

        val hit = bestPart ?: return null
        val dist = bestT * maxDist
        return RaycastResult(
            instance = hit,
            position = cframe.position + direction * bestT,
            normal = bestNormal,
            distance = dist,
            material = hit.material
        )
    }

    private fun sweepObbVsObb(
        cfA: CFrame,
        sizeA: Vec3,
        velA: Vec3,
        cfB: CFrame,
        sizeB: Vec3
    ): Pair<Float, Vec3>? {
        val hA = sizeA * 0.5f
        val hB = sizeB * 0.5f
        val axesA = arrayOf(cfA.rightVector, cfA.upVector, -cfA.lookVector)
        val axesB = arrayOf(cfB.rightVector, cfB.upVector, -cfB.lookVector)
        val deltaCenter = cfA.position - cfB.position

        val axes = ArrayList<Vec3>(15)
        axes.addAll(axesA)
        axes.addAll(axesB)
        for (a in axesA) {
            for (b in axesB) {
                val c = a.cross(b)
                if (c.lengthSq() > 1e-5f) axes.add(c.normalized())
            }
        }

        var tFirst = 0f
        var tLast = 1f
        var hitAxis = -velA.normalized()

        for (axis in axes) {
            val projA = abs(axis.dot(axesA[0])) * hA.x + abs(axis.dot(axesA[1])) * hA.y + abs(axis.dot(axesA[2])) * hA.z
            val projB = abs(axis.dot(axesB[0])) * hB.x + abs(axis.dot(axesB[1])) * hB.y + abs(axis.dot(axesB[2])) * hB.z
            val radiusSum = projA + projB
            val dist0 = deltaCenter.dot(axis)
            val v = velA.dot(axis)

            if (abs(v) < 1e-6f) {
                if (abs(dist0) > radiusSum) return null
            } else {
                var t0 = (-radiusSum - dist0) / v
                var t1 = (radiusSum - dist0) / v
                val signNormal = if (v > 0f) -axis else axis
                if (t0 > t1) {
                    val tmp = t0
                    t0 = t1
                    t1 = tmp
                }
                if (t0 > tFirst) {
                    tFirst = t0
                    hitAxis = signNormal
                }
                if (t1 < tLast) tLast = t1
                if (tFirst > tLast || tLast < 0f || tFirst > 1f) return null
            }
        }
        return tFirst.coerceIn(0f, 1f) to hitAxis.normalized()
    }

    private fun isSelfOrDescendant(candidate: RbxInstance, root: RbxInstance): Boolean {
        var cur: RbxInstance? = candidate
        while (cur != null) {
            if (cur === root) return true
            cur = cur.parent
        }
        return false
    }
}
