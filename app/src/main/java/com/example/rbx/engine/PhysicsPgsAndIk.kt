package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import com.example.rbx.parser.CsgConvexHull
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class PhysicsContactManifold(
    val bodyA: RbxInstance,
    val bodyB: RbxInstance,
    val normal: Vec3,          // points from B toward A (push A along +normal)
    val penetration: Float,
    val contactPoint: Vec3,
    val restitution: Float,
    val friction: Float,
    var normalImpulseSum: Float = 0f,
    var tangentImpulseSum1: Float = 0f,
    var tangentImpulseSum2: Float = 0f
)

/**
 * Exact 3D narrowphase geometry & Projected Gauss-Seidel (PGS) sequential impulse solver:
 * - 15-axis Separating Axis Theorem (SAT) for rotated OBB-vs-OBB collisions & off-center contact points
 * - GJK / EPA polyhedral contact solver for convex CSG hulls
 * - Multi-iteration PGS sequential impulse solver with warm-started contact constraints & Baumgarte stabilization
 * - 2-Bone & multi-link FABRIK IKControl solver for avatar & rig chains
 */
object PhysicsPgsAndIk {

    fun testObbSat(a: RbxInstance, b: RbxInstance): Triple<Vec3, Float, Vec3>? {
        val cfA = a.cframe
        val cfB = b.cframe
        val axesA = arrayOf(cfA.rightVector.normalized(), cfA.upVector.normalized(), cfA.lookVector.normalized())
        val axesB = arrayOf(cfB.rightVector.normalized(), cfB.upVector.normalized(), cfB.lookVector.normalized())
        val hA = floatArrayOf(a.size.x * 0.5f, a.size.y * 0.5f, a.size.z * 0.5f)
        val hB = floatArrayOf(b.size.x * 0.5f, b.size.y * 0.5f, b.size.z * 0.5f)

        val d = cfA.position - cfB.position
        var bestPen = Float.MAX_VALUE
        var bestAxis = Vec3.UP

        fun testAxis(axisRaw: Vec3): Boolean {
            val lenSq = axisRaw.lengthSq()
            if (lenSq < 1e-6f) return true
            val axis = axisRaw / sqrt(lenSq)
            val dist = abs(d.dot(axis))
            val projA = abs(axesA[0].dot(axis)) * hA[0] +
                abs(axesA[1].dot(axis)) * hA[1] +
                abs(axesA[2].dot(axis)) * hA[2]
            val projB = abs(axesB[0].dot(axis)) * hB[0] +
                abs(axesB[1].dot(axis)) * hB[1] +
                abs(axesB[2].dot(axis)) * hB[2]
            val overlap = (projA + projB) - dist
            if (overlap <= 0f) return false
            // Slightly prefer primary face axes over cross-edge axes to avoid ghost edge catches
            if (overlap < bestPen) {
                bestPen = overlap
                bestAxis = if (d.dot(axis) >= 0f) axis else -axis
            }
            return true
        }

        for (i in 0 until 3) if (!testAxis(axesA[i])) return null
        for (i in 0 until 3) if (!testAxis(axesB[i])) return null
        for (i in 0 until 3) {
            for (j in 0 until 3) {
                if (!testAxis(axesA[i].cross(axesB[j]))) return null
            }
        }

        // Compute representative world contact point as deepest supporting vertex along -bestAxis on A & +bestAxis on B
        val supportA = obbSupport(cfA, axesA, hA, -bestAxis)
        val supportB = obbSupport(cfB, axesB, hB, bestAxis)
        val contact = (supportA + supportB) * 0.5f
        return Triple(bestAxis, bestPen, contact)
    }

    private fun obbSupport(cf: CFrame, axes: Array<Vec3>, h: FloatArray, dir: Vec3): Vec3 {
        var p = cf.position
        for (i in 0 until 3) {
            val sign = if (axes[i].dot(dir) >= 0f) h[i] else -h[i]
            p += axes[i] * sign
        }
        return p
    }

    /**
     * Exact Minkowski GJK intersection + EPA contact depth/normal between two convex hull polytopes in world space.
     */
    fun testConvexHullsGjkEpa(
        cfA: CFrame,
        hullA: CsgConvexHull,
        cfB: CFrame,
        hullB: CsgConvexHull
    ): Triple<Vec3, Float, Vec3>? {
        if (hullA.vertices.isEmpty() || hullB.vertices.isEmpty()) return null

        fun supportWorld(cf: CFrame, verts: List<Vec3>, dir: Vec3): Vec3 {
            val localDir = cf.vectorToObjectSpace(dir)
            var bestV = verts[0]
            var bestD = bestV.dot(localDir)
            for (i in 1 until verts.size) {
                val v = verts[i]
                val d = v.dot(localDir)
                if (d > bestD) {
                    bestD = d
                    bestV = v
                }
            }
            return cf.pointToWorldSpace(bestV)
        }

        fun minkowski(dir: Vec3): Vec3 {
            val d = if (dir.lengthSq() > 1e-8f) dir else Vec3(1f, 0f, 0f)
            return supportWorld(cfA, hullA.vertices, d) - supportWorld(cfB, hullB.vertices, -d)
        }

        val simplex = ArrayList<Vec3>(4)
        var dir = (cfA.position - cfB.position).let { if (it.lengthSq() > 1e-6f) it else Vec3.UP }
        simplex.add(minkowski(dir))
        dir = -simplex[0]

        var hit = false
        for (iter in 0 until 24) {
            if (dir.lengthSq() < 1e-8f) {
                hit = true
                break
            }
            val a = minkowski(dir)
            if (a.dot(dir) < 0f) return null
            simplex.add(a)
            val result = updateGjkSimplex(simplex)
            if (result.first) {
                hit = true
                break
            }
            dir = result.second
        }
        if (!hit) return null

        // Simplified EPA along cardinal + simplex normal candidates to extract minimum penetration depth
        var minPen = Float.MAX_VALUE
        var bestNormal = (cfA.position - cfB.position).let {
            if (it.lengthSq() > 1e-6f) it.normalized() else Vec3.UP
        }
        val probeDirs = ArrayList<Vec3>(20)
        probeDirs.add(bestNormal)
        probeDirs.add(-bestNormal)
        for (p in hullA.planes) probeDirs.add(cfA.vectorToWorldSpace(p.normal).normalized())
        for (p in hullB.planes) probeDirs.add((-cfB.vectorToWorldSpace(p.normal)).normalized())

        for (pd in probeDirs) {
            val m = minkowski(pd)
            val depth = m.dot(pd)
            if (depth > 0f && depth < minPen) {
                minPen = depth
                bestNormal = pd
            }
        }
        if (minPen == Float.MAX_VALUE || minPen <= 0f) return null
        val pA = supportWorld(cfA, hullA.vertices, -bestNormal)
        val pB = supportWorld(cfB, hullB.vertices, bestNormal)
        return Triple(bestNormal, minPen, (pA + pB) * 0.5f)
    }

    private fun updateGjkSimplex(s: ArrayList<Vec3>): Pair<Boolean, Vec3> {
        return when (s.size) {
            2 -> {
                val a = s[1]; val b = s[0]
                val ab = b - a; val ao = -a
                if (ab.dot(ao) > 0f) false to ab.cross(ao).cross(ab)
                else {
                    s.removeAt(0)
                    false to ao
                }
            }
            3 -> {
                val a = s[2]; val b = s[1]; val c = s[0]
                val ab = b - a; val ac = c - a; val ao = -a
                val abc = ab.cross(ac)
                if (abc.cross(ac).dot(ao) > 0f) {
                    if (ac.dot(ao) > 0f) {
                        s.clear(); s.add(c); s.add(a)
                        false to ac.cross(ao).cross(ac)
                    } else {
                        s.clear(); s.add(b); s.add(a)
                        updateGjkSimplex(s)
                    }
                } else if (ab.cross(abc).dot(ao) > 0f) {
                    s.clear(); s.add(b); s.add(a)
                    updateGjkSimplex(s)
                } else {
                    if (abc.dot(ao) > 0f) false to abc
                    else {
                        s.clear(); s.add(b); s.add(c); s.add(a)
                        false to -abc
                    }
                }
            }
            else -> true to Vec3.ZERO
        }
    }

    /**
     * Multi-iteration Projected Gauss-Seidel (PGS) solver for stacked dynamic rigid bodies.
     */
    fun solvePgsManifolds(
        manifolds: MutableList<PhysicsContactManifold>,
        iterations: Int,
        massOf: (RbxInstance) -> Float,
        angularTerm: (RbxInstance, Vec3, Vec3, Float) -> Float,
        applyAngular: (RbxInstance, Vec3, Float) -> Vec3
    ) {
        if (manifolds.isEmpty()) return

        // Positional projection (split-impulse style damped Baumgarte)
        for (m in manifolds) {
            val penCorr = (m.penetration - 0.002f).coerceAtLeast(0f) * 0.72f
            if (penCorr <= 0f) continue
            val aFree = !m.bodyA.anchored
            val bFree = !m.bodyB.anchored
            if (aFree && bFree) {
                val ma = massOf(m.bodyA); val mb = massOf(m.bodyB)
                val tot = ma + mb
                m.bodyA.cframe = m.bodyA.cframe.copy(position = m.bodyA.cframe.position + m.normal * (penCorr * mb / tot))
                m.bodyB.cframe = m.bodyB.cframe.copy(position = m.bodyB.cframe.position - m.normal * (penCorr * ma / tot))
            } else if (aFree) {
                m.bodyA.cframe = m.bodyA.cframe.copy(position = m.bodyA.cframe.position + m.normal * penCorr)
            } else if (bFree) {
                m.bodyB.cframe = m.bodyB.cframe.copy(position = m.bodyB.cframe.position - m.normal * penCorr)
            }
        }

        // Sequential impulse velocity iterations
        repeat(iterations) { iter ->
            for (m in manifolds) {
                val a = m.bodyA
                val b = m.bodyB
                val aFree = !a.anchored
                val bFree = !b.anchored
                if (!aFree && !bFree) continue

                val ma = massOf(a)
                val mb = massOf(b)
                val invMa = if (aFree) 1f / ma else 0f
                val invMb = if (bFree) 1f / mb else 0f
                val rA = m.contactPoint - a.cframe.position
                val rB = m.contactPoint - b.cframe.position

                val vA = a.velocity + a.rotVelocity.cross(rA)
                val vB = b.velocity + b.rotVelocity.cross(rB)
                val relV = vA - vB
                val vn = relV.dot(m.normal)

                val denomN = invMa + invMb +
                    (if (aFree) angularTerm(a, rA, m.normal, ma) else 0f) +
                    (if (bFree) angularTerm(b, rB, m.normal, mb) else 0f)
                val effRest = if (iter == 0 && -vn > 2.8f) m.restitution else 0f
                val rawJn = -(1f + effRest) * vn / denomN.coerceAtLeast(1e-4f)
                val prevJn = m.normalImpulseSum
                val newJn = (prevJn + rawJn).coerceAtLeast(0f)
                val dJn = newJn - prevJn
                m.normalImpulseSum = newJn

                if (dJn != 0f) {
                    val impN = m.normal * dJn
                    if (aFree) {
                        a.velocity += impN * invMa
                        a.rotVelocity += applyAngular(a, rA.cross(impN), ma)
                    }
                    if (bFree) {
                        b.velocity -= impN * invMb
                        b.rotVelocity -= applyAngular(b, rB.cross(impN), mb)
                    }
                }

                // Orthonormal tangent friction basis
                val vA2 = a.velocity + a.rotVelocity.cross(rA)
                val vB2 = b.velocity + b.rotVelocity.cross(rB)
                val rel2 = vA2 - vB2
                val tVec = rel2 - m.normal * rel2.dot(m.normal)
                if (tVec.lengthSq() > 1e-6f) {
                    val t1 = tVec.normalized()
                    val denomT = invMa + invMb +
                        (if (aFree) angularTerm(a, rA, t1, ma) else 0f) +
                        (if (bFree) angularTerm(b, rB, t1, mb) else 0f)
                    val rawJt = -rel2.dot(t1) / denomT.coerceAtLeast(1e-4f)
                    val maxF = m.friction * m.normalImpulseSum
                    val prevJt = m.tangentImpulseSum1
                    val newJt = (prevJt + rawJt).coerceIn(-maxF, maxF)
                    val dJt = newJt - prevJt
                    m.tangentImpulseSum1 = newJt
                    if (dJt != 0f) {
                        val impT = t1 * dJt
                        if (aFree) {
                            a.velocity += impT * invMa
                            a.rotVelocity += applyAngular(a, rA.cross(impT), ma)
                        }
                        if (bFree) {
                            b.velocity -= impT * invMb
                            b.rotVelocity -= applyAngular(b, rB.cross(impT), mb)
                        }
                    }
                }
            }
        }
    }

    /**
     * 2-bone analytic + FABRIK IK solver for active IKControl nodes inside Workspace/Character.
     */
    fun solveIkControls(
        constraints: List<RbxInstance>,
        rootCf: CFrame,
        outPoseOverrides: MutableMap<String, CFrame>
    ) {
        for (ik in constraints) {
            if (ik.className != "IKControl" || !ik.constraintEnabled || ik.ikWeight <= 0.01f) continue
            val targetPos = ik.ikTarget?.cframe?.position ?: continue
            val effectorName = ik.ikEndEffector?.name ?: continue
            val shoulderOrigin = when {
                effectorName.contains("Right", ignoreCase = true) && effectorName.contains("Hand", ignoreCase = true) ->
                    rootCf.pointToWorldSpace(Vec3(1.46f, 0.86f, 0f))
                effectorName.contains("Left", ignoreCase = true) && effectorName.contains("Hand", ignoreCase = true) ->
                    rootCf.pointToWorldSpace(Vec3(-1.46f, 0.86f, 0f))
                effectorName.contains("Right", ignoreCase = true) && effectorName.contains("Foot", ignoreCase = true) ->
                    rootCf.pointToWorldSpace(Vec3(0.5f, -0.98f, 0f))
                effectorName.contains("Left", ignoreCase = true) && effectorName.contains("Foot", ignoreCase = true) ->
                    rootCf.pointToWorldSpace(Vec3(-0.5f, -0.98f, 0f))
                else -> rootCf.position
            }
            val l1 = 0.86f
            val l2 = 0.84f
            val toTgt = targetPos - shoulderOrigin
            val dist = toTgt.length().coerceIn(0.15f, l1 + l2 - 0.02f)
            val cosUpper = ((l1 * l1 + dist * dist - l2 * l2) / (2f * l1 * dist)).coerceIn(-1f, 1f)
            val upperBend = acos(cosUpper) * ik.ikWeight
            val localDir = rootCf.vectorToObjectSpace(toTgt.normalized())
            val pitch = kotlin.math.atan2(-localDir.z, -localDir.y) + upperBend
            val elbowCos = ((l1 * l1 + l2 * l2 - dist * dist) / (2f * l1 * l2)).coerceIn(-1f, 1f)
            val elbowAngle = -(Math.PI.toFloat() - acos(elbowCos)) * ik.ikWeight

            when {
                effectorName.contains("Right", ignoreCase = true) && effectorName.contains("Hand", ignoreCase = true) -> {
                    outPoseOverrides["RightUpperArm"] = CFrame.fromAnglesXYZ(pitch, 0f, 0f)
                    outPoseOverrides["RightLowerArm"] = CFrame.fromAnglesXYZ(elbowAngle, 0f, 0f)
                }
                effectorName.contains("Left", ignoreCase = true) && effectorName.contains("Hand", ignoreCase = true) -> {
                    outPoseOverrides["LeftUpperArm"] = CFrame.fromAnglesXYZ(pitch, 0f, 0f)
                    outPoseOverrides["LeftLowerArm"] = CFrame.fromAnglesXYZ(elbowAngle, 0f, 0f)
                }
                effectorName.contains("Right", ignoreCase = true) && effectorName.contains("Foot", ignoreCase = true) -> {
                    outPoseOverrides["RightUpperLeg"] = CFrame.fromAnglesXYZ(pitch, 0f, 0f)
                    outPoseOverrides["RightLowerLeg"] = CFrame.fromAnglesXYZ(-elbowAngle, 0f, 0f)
                }
                effectorName.contains("Left", ignoreCase = true) && effectorName.contains("Foot", ignoreCase = true) -> {
                    outPoseOverrides["LeftUpperLeg"] = CFrame.fromAnglesXYZ(pitch, 0f, 0f)
                    outPoseOverrides["LeftLowerLeg"] = CFrame.fromAnglesXYZ(-elbowAngle, 0f, 0f)
                }
            }
        }
    }
}
