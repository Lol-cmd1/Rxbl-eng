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

    fun raycast(
        place: RbxPlace,
        origin: Vec3,
        direction: Vec3,
        filterList: List<RbxInstance> = emptyList(),
        isInclude: Boolean = false
    ): RaycastResult? {
        val maxDist = direction.length()
        if (maxDist <= 1e-4f) return null
        val dirNorm = direction / maxDist

        var bestDist = maxDist
        var bestPart: RbxInstance? = null
        var bestLocalNormal = Vec3.UP

        for (part in place.allParts) {
            if (!part.canCollide && !part.isBasePart) continue
            val matchedFilter = filterList.any { f -> isSelfOrDescendant(part, f) }
            if (isInclude && !matchedFilter) continue
            if (!isInclude && matchedFilter) continue

            val localOrigin = part.cframe.pointToObjectSpace(origin)
            val localDir = part.cframe.vectorToObjectSpace(dirNorm)
            val (d, ln) = raycastPartLocal(localOrigin, localDir, part) ?: continue
            if (d in 0f..bestDist) {
                bestDist = d
                bestPart = part
                bestLocalNormal = ln
            }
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

    private fun isSelfOrDescendant(candidate: RbxInstance, root: RbxInstance): Boolean {
        var cur: RbxInstance? = candidate
        while (cur != null) {
            if (cur === root) return true
            cur = cur.parent
        }
        return false
    }
}
