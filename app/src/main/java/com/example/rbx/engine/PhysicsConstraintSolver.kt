package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Solves mechanical joints, springs, ropes, body movers, and collision-exclusion pairs.
 */
internal object PhysicsConstraintSolver {

    fun isWeldLikeClass(className: String): Boolean =
        className == "WeldConstraint" || className == "Weld" || className == "ManualWeld" ||
            className == "Glue" || className == "Snap"

    fun noCollisionPairKey(a: RbxInstance, b: RbxInstance): String =
        if (a.id <= b.id) "${a.id}\u0000${b.id}" else "${b.id}\u0000${a.id}"

    fun refreshNoCollisionPairs(constraints: List<RbxInstance>, outPairs: HashSet<String>) {
        outPairs.clear()
        for (c in constraints) {
            if (!c.constraintEnabled) continue
            when (c.className) {
                "NoCollisionConstraint" -> {
                    val p0 = c.part0 ?: continue
                    val p1 = c.part1 ?: continue
                    outPairs.add(noCollisionPairKey(p0, p1))
                }
                "WeldConstraint", "Weld", "ManualWeld", "Glue", "Snap", "Motor6D", "Rotate",
                "RigidConstraint", "HingeConstraint", "BallSocketConstraint",
                "UniversalConstraint", "PrismaticConstraint", "CylindricalConstraint" -> {
                    val p0 = c.attachment0?.parent?.takeIf { it.isBasePart }
                        ?: c.part0 ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    val p1 = c.attachment1?.parent?.takeIf { it.isBasePart } ?: c.part1 ?: continue
                    if (p0 !== p1) {
                        outPairs.add(noCollisionPairKey(p0, p1))
                    }
                }
            }
        }
    }

    fun isNoCollisionPair(a: RbxInstance, b: RbxInstance, pairs: HashSet<String>): Boolean =
        pairs.isNotEmpty() && noCollisionPairKey(a, b) in pairs

    private fun resolveConstraintEndpoint(att: RbxInstance?, part: RbxInstance?): Pair<RbxInstance?, Vec3> {
        if (att != null) {
            val host = att.parent?.takeIf { it.isBasePart } ?: part
            return host to att.resolveWorldCFrame().position
        }
        return part to (part?.cframe?.position ?: Vec3.ZERO)
    }

    private fun resolveRelativeFrame(c: RbxInstance, host: RbxInstance): CFrame = when {
        c.relativeTo.equals("World", ignoreCase = true) -> CFrame.IDENTITY
        c.relativeTo.equals("Attachment1", ignoreCase = true) -> c.attachment1?.resolveWorldCFrame() ?: host.cframe
        else -> c.attachment0?.resolveWorldCFrame() ?: host.cframe
    }

    private fun clampVecByMaxForce(v: Vec3, maxVec: Vec3, dt: Float, mass: Float): Vec3 {
        val factor = (dt / mass.coerceAtLeast(0.25f)).coerceAtLeast(1e-4f)
        return Vec3(
            v.x.coerceIn(-maxVec.x * factor, maxVec.x * factor),
            v.y.coerceIn(-maxVec.y * factor, maxVec.y * factor),
            v.z.coerceIn(-maxVec.z * factor, maxVec.z * factor)
        )
    }

    fun stepConstraints(
        dt: Float,
        place: RbxPlace,
        constraintsScratch: ArrayList<RbxInstance>
    ) {
        if (place.constraints.isEmpty()) return
        constraintsScratch.clear()
        constraintsScratch.addAll(place.constraints)
        for (i in constraintsScratch.indices) {
            val c = constraintsScratch[i]
            if (!c.constraintEnabled) continue
            when (c.className) {
                "WeldConstraint", "Weld", "ManualWeld", "Glue", "Snap" -> {
                    val p0 = c.part0 ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    val p1 = c.part1 ?: continue
                    val rel = c.weldRelCFrame ?: run {
                        val computed = if (c.className != "WeldConstraint" && (c.c0 != CFrame.IDENTITY || c.c1 != CFrame.IDENTITY)) {
                            c.c0 * c.c1.inverse()
                        } else {
                            p0.cframe.inverse() * p1.cframe
                        }
                        c.weldRelCFrame = computed
                        computed
                    }
                    if (!p1.anchored) {
                        p1.cframe = p0.cframe * rel
                        p1.velocity = p0.velocity
                        p1.rotVelocity = p0.rotVelocity
                    } else if (!p0.anchored) {
                        p0.cframe = p1.cframe * rel.inverse()
                        p0.velocity = p1.velocity
                        p0.rotVelocity = p1.rotVelocity
                    }
                }
                "Motor6D", "Rotate" -> {
                    val p0 = c.part0 ?: continue
                    val p1 = c.part1 ?: continue
                    if (abs(c.desiredAngle - c.currentAngle) > 1e-4f) {
                        val step = c.maxVelocity.coerceAtLeast(0.01f) * 60f * dt
                        val diff = c.desiredAngle - c.currentAngle
                        c.currentAngle = if (abs(diff) <= step) c.desiredAngle else c.currentAngle + kotlin.math.sign(diff) * step
                        c.motorTransform = CFrame.fromAnglesXYZ(c.currentAngle, 0f, 0f)
                    }
                    if (!p1.anchored) {
                        p1.cframe = p0.cframe * c.c0 * c.motorTransform * c.c1.inverse()
                        p1.velocity = p0.velocity
                    }
                }
                "HingeConstraint" -> {
                    val a0 = c.attachment0
                    val a1 = c.attachment1
                    val p0 = a0?.parent?.takeIf { it.isBasePart } ?: c.part0
                    val p1 = a1?.parent?.takeIf { it.isBasePart } ?: c.part1
                    val a0Local = a0?.cframe ?: CFrame.IDENTITY
                    val a1Local = a1?.cframe ?: CFrame.IDENTITY
                    val a0World = if (p0 != null) p0.cframe * a0Local else (a0?.resolveWorldCFrame() ?: continue)
                    val a1World = if (p1 != null) p1.cframe * a1Local else (a1?.resolveWorldCFrame() ?: continue)
                    val p0Free = p0 != null && !p0.anchored
                    val p1Free = p1 != null && !p1.anchored
                    if (!p0Free && !p1Free) continue

                    val isMotor = c.actuatorType.contains("Motor", ignoreCase = true)
                    val isServo = c.actuatorType.contains("Servo", ignoreCase = true)

                    fun shortestArc(fromDir: Vec3, toDir: Vec3, fallbackAxis: Vec3): CFrame {
                        val dot = fromDir.dot(toDir).coerceIn(-1f, 1f)
                        return when {
                            dot > 0.99995f -> CFrame.IDENTITY
                            dot < -0.99995f -> CFrame.fromAxisAngle(fallbackAxis, Math.PI.toFloat())
                            else -> CFrame.fromAxisAngle(fromDir.cross(toDir), kotlin.math.acos(dot))
                        }
                    }

                    if (p0Free && p1Free) {
                        // Two unanchored bodies: split position & axis correction by inverse mass
                        val m0 = PhysicsDynamicsSolver.partMass(p0!!)
                        val m1 = PhysicsDynamicsSolver.partMass(p1!!)
                        val tot = m0 + m1
                        val delta = a1World.position - a0World.position
                        if (delta.lengthSq() > 1e-6f) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + delta * (m1 / tot))
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - delta * (m0 / tot))
                        }
                        val axis0 = a0World.rightVector.normalized()
                        val axis1 = a1World.rightVector.normalized()
                        val alignRot = shortestArc(axis1, axis0, a0World.upVector.normalized())
                        val midPos = p1.cframe.position
                        p1.cframe = (alignRot * p1.cframe).copy(position = midPos).orthonormalize()
                        if (isMotor && abs(c.angularVelocityScalar) > 0.001f) {
                            val spin = CFrame.fromAxisAngle(axis0, c.angularVelocityScalar * dt)
                            val piv = p0.cframe * a0Local
                            val rel = p1.cframe.position - piv.position
                            p1.cframe = (spin * p1.cframe).copy(position = piv.position + spin.vectorToWorldSpace(rel)).orthonormalize()
                            p1.rotVelocity = p0.rotVelocity + axis0 * c.angularVelocityScalar
                        }
                        val pivotPos = (p0.cframe * a0Local).position
                        val r0 = p0.cframe.position - pivotPos
                        val r1 = p1.cframe.position - pivotPos
                        val vPiv0 = p0.velocity + p0.rotVelocity.cross(r0)
                        val vPiv1 = p1.velocity + p1.rotVelocity.cross(r1)
                        val relVPiv = vPiv1 - vPiv0
                        p0.velocity += relVPiv * (m1 / tot)
                        p1.velocity -= relVPiv * (m0 / tot)
                    } else {
                        // One anchored/fixed, one free
                        val anchorPart = if (p1Free) p0 else p1
                        val freePart = if (p1Free) p1!! else p0!!
                        val anchorAttWorld = if (p1Free) a0World else a1World
                        val freeAttLocal = if (p1Free) a1Local else a0Local
                        val freeAttWorld = if (p1Free) a1World else a0World
                        val motorSign = if (p1Free) 1f else -1f

                        val axis0 = anchorAttWorld.rightVector.normalized()
                        val axis1 = freeAttWorld.rightVector.normalized()
                        val alignRot = shortestArc(axis1, axis0, anchorAttWorld.upVector.normalized())
                        var newRot = (alignRot * freePart.cframe).copy(position = Vec3.ZERO).orthonormalize()

                        if (isMotor && abs(c.angularVelocityScalar) > 0.001f) {
                            val dAngle = c.angularVelocityScalar * motorSign * dt
                            val spinRot = CFrame.fromAxisAngle(axis0, dAngle)
                            newRot = (spinRot * newRot).orthonormalize()
                            freePart.rotVelocity = (anchorPart?.rotVelocity ?: Vec3.ZERO) + axis0 * (c.angularVelocityScalar * motorSign)
                        } else if (isServo) {
                            val u0 = anchorAttWorld.upVector.normalized()
                            val u1 = (newRot * freeAttLocal).upVector.normalized()
                            val sinA = u0.cross(u1).dot(axis0)
                            val cosA = u0.dot(u1)
                            val curDeg = Math.toDegrees(kotlin.math.atan2(sinA.toDouble(), cosA.toDouble())).toFloat()
                            val errRad = Math.toRadians((c.targetAngle - curDeg).toDouble()).toFloat()
                            val stepAng = errRad.coerceIn(-c.maxAngularVelocity * dt, c.maxAngularVelocity * dt)
                            newRot = (CFrame.fromAxisAngle(axis0, stepAng) * newRot).orthonormalize()
                            freePart.rotVelocity = (anchorPart?.rotVelocity ?: Vec3.ZERO)
                        } else {
                            // Passive hinge: keep only angular velocity around the hinge axis
                            val anchorW = anchorPart?.rotVelocity ?: Vec3.ZERO
                            val relW = freePart.rotVelocity - anchorW
                            freePart.rotVelocity = anchorW + axis0 * relW.dot(axis0)
                        }

                        if (c.limitsEnabled) {
                            val u0 = anchorAttWorld.upVector.normalized()
                            val u1 = (newRot * freeAttLocal).upVector.normalized()
                            val curDeg = Math.toDegrees(kotlin.math.atan2(u0.cross(u1).dot(axis0).toDouble(), u0.dot(u1).toDouble())).toFloat()
                            val lo = min(c.lowerAngle, c.upperAngle)
                            val hi = max(c.lowerAngle, c.upperAngle)
                            val clamped = curDeg.coerceIn(lo, hi)
                            if (abs(clamped - curDeg) > 0.01f) {
                                val corrRad = Math.toRadians((clamped - curDeg).toDouble()).toFloat()
                                newRot = (CFrame.fromAxisAngle(axis0, corrRad) * newRot).orthonormalize()
                                freePart.rotVelocity = anchorPart?.rotVelocity ?: Vec3.ZERO
                            }
                        }

                        val pinnedPos = anchorAttWorld.position - newRot.vectorToWorldSpace(freeAttLocal.position)
                        freePart.cframe = newRot.copy(position = pinnedPos)

                        val r = freePart.cframe.position - anchorAttWorld.position
                        val anchorV = anchorPart?.velocity ?: Vec3.ZERO
                        if (isMotor) {
                            freePart.velocity = anchorV + freePart.rotVelocity.cross(r)
                        } else {
                            // Remove linear velocity mismatch at the pivot while preserving tangential swing
                            val vPivot = freePart.velocity + freePart.rotVelocity.cross(r) - anchorV
                            freePart.velocity -= vPivot
                        }
                    }
                }
                "BallSocketConstraint" -> {
                    val (p0, pos0) = resolveConstraintEndpoint(c.attachment0, c.part0)
                    val (p1, pos1) = resolveConstraintEndpoint(c.attachment1, c.part1)
                    if (p0 == null || p1 == null) continue
                    val delta = pos1 - pos0
                    val dist = delta.length()
                    if (dist > 1e-4f) {
                        val dir = delta / dist
                        val p0Free = !p0.anchored
                        val p1Free = !p1.anchored
                        if (p0Free && p1Free) {
                            val m0 = PhysicsDynamicsSolver.partMass(p0)
                            val m1 = PhysicsDynamicsSolver.partMass(p1)
                            val tot = m0 + m1
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + dir * (dist * m1 / tot))
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - dir * (dist * m0 / tot))
                            val relV = (p1.velocity - p0.velocity).dot(dir)
                            if (abs(relV) > 1e-4f) {
                                p0.velocity += dir * (relV * m1 / tot)
                                p1.velocity -= dir * (relV * m0 / tot)
                            }
                        } else if (p1Free) {
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - delta)
                            val vn = p1.velocity.dot(dir)
                            p1.velocity -= dir * vn
                        } else if (p0Free) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + delta)
                            val vn = p0.velocity.dot(dir)
                            p0.velocity -= dir * vn
                        }
                    }
                    if (c.limitsEnabled && !p1.anchored) {
                        val axis0 = (c.attachment0?.resolveWorldCFrame() ?: p0.cframe).rightVector.normalized()
                        val axis1 = (c.attachment1?.resolveWorldCFrame() ?: p1.cframe).rightVector.normalized()
                        val dot = axis0.dot(axis1).coerceIn(-1f, 1f)
                        val angleRad = kotlin.math.acos(dot)
                        val maxRad = (c.upperAngle.coerceIn(1f, 179f) * Math.PI.toFloat() / 180f)
                        if (angleRad > maxRad) {
                            val cross = axis1.cross(axis0)
                            if (cross.lengthSq() > 1e-6f) {
                                val rot = CFrame.fromAxisAngle(cross.normalized(), angleRad - maxRad)
                                val pivot = c.attachment0?.resolveWorldCFrame()?.position ?: pos0
                                val relPos = p1.cframe.position - pivot
                                p1.cframe = (rot * p1.cframe).copy(position = pivot + rot.vectorToWorldSpace(relPos)).orthonormalize()
                            }
                        }
                    }
                }
                "PrismaticConstraint", "CylindricalConstraint" -> {
                    val a0 = c.attachment0
                    val a1 = c.attachment1
                    val p0 = a0?.parent?.takeIf { it.isBasePart } ?: c.part0 ?: continue
                    val p1 = a1?.parent?.takeIf { it.isBasePart } ?: c.part1 ?: continue
                    val a0Cf = a0?.resolveWorldCFrame() ?: p0.cframe
                    val a1Pos = a1?.resolveWorldCFrame()?.position ?: p1.cframe.position
                    val axis = a0Cf.rightVector.normalized().let { if (it.lengthSq() < 1e-5f) Vec3(1f, 0f, 0f) else it }

                    val offsetWorld = a1Pos - a0Cf.position
                    var slideProj = offsetWorld.dot(axis)
                    val freePart = when {
                        !p1.anchored -> p1
                        !p0.anchored -> p0
                        else -> null
                    } ?: continue
                    val anchorPart = if (freePart === p1) p0 else p1

                    if (c.className == "PrismaticConstraint") {
                        val a1LocalRot = a1?.cframe ?: CFrame.IDENTITY
                        val targetRot = (a0Cf * a1LocalRot.inverse()).copy(position = freePart.cframe.position)
                        freePart.cframe = targetRot
                        freePart.rotVelocity = anchorPart.rotVelocity
                    } else if (c.actuatorType.contains("Motor", ignoreCase = true) && abs(c.angularVelocityScalar) > 0.001f) {
                        val spin = CFrame.fromAxisAngle(axis, c.angularVelocityScalar * dt)
                        freePart.cframe = (spin * freePart.cframe).copy(position = freePart.cframe.position).orthonormalize()
                        freePart.rotVelocity = axis * c.angularVelocityScalar
                    }

                    val a1CurrPos = a1?.resolveWorldCFrame()?.position ?: p1.cframe.position
                    val deltaLine = a1CurrPos - a0Cf.position
                    slideProj = deltaLine.dot(axis)
                    val perpError = deltaLine - axis * slideProj
                    if (freePart === p1) {
                        p1.cframe = p1.cframe.copy(position = p1.cframe.position - perpError)
                        p1.velocity = axis * p1.velocity.dot(axis)
                    } else {
                        p0.cframe = p0.cframe.copy(position = p0.cframe.position + perpError)
                        p0.velocity = axis * p0.velocity.dot(axis)
                    }

                    if (c.actuatorType.equals("Motor", ignoreCase = true)) {
                        val targetSpeed = c.moverVelocity.x.let { if (abs(it) > 1e-4f) it else c.maxVelocity * 0.25f }
                            .coerceIn(-c.maxVelocity, c.maxVelocity)
                        val curSpeed = freePart.velocity.dot(axis)
                        val maxDelta = c.motorMaxAcceleration * dt
                        val dv = (targetSpeed - curSpeed).coerceIn(-maxDelta, maxDelta)
                        freePart.velocity += axis * dv
                    } else if (c.actuatorType.equals("Servo", ignoreCase = true)) {
                        val err = c.targetPosition - slideProj
                        val desiredV = (err * 8f).coerceIn(-c.maxVelocity, c.maxVelocity)
                        freePart.velocity = axis * desiredV
                    }

                    if (c.limitsEnabled) {
                        val lo = min(c.lowerLimit, c.upperLimit)
                        val hi = max(c.lowerLimit, c.upperLimit)
                        val clamped = slideProj.coerceIn(lo, hi)
                        if (abs(clamped - slideProj) > 1e-4f) {
                            val fix = axis * (clamped - slideProj)
                            freePart.cframe = freePart.cframe.copy(position = freePart.cframe.position + fix)
                            freePart.velocity -= axis * freePart.velocity.dot(axis)
                        }
                    }
                }
                "RopeConstraint" -> {
                    val (p0, pos0) = resolveConstraintEndpoint(c.attachment0, c.part0)
                    val (p1, pos1) = resolveConstraintEndpoint(c.attachment1, c.part1)
                    if (p0 == null || p1 == null) continue
                    val delta = pos1 - pos0
                    val dist = delta.length()
                    if (dist > c.ropeLength && dist > 1e-4f) {
                        val dir = delta / dist
                        val excess = dist - c.ropeLength
                        val p0Free = !p0.anchored
                        val p1Free = !p1.anchored
                        if (p1Free && p0Free) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + dir * (excess * 0.5f))
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - dir * (excess * 0.5f))
                            val relV = (p1.velocity - p0.velocity).dot(dir)
                            if (relV > 0f) {
                                p0.velocity += dir * (relV * 0.5f)
                                p1.velocity -= dir * (relV * 0.5f)
                            }
                        } else if (p1Free) {
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - dir * excess)
                            val vn = p1.velocity.dot(dir)
                            if (vn > 0f) p1.velocity -= dir * vn
                        } else if (p0Free) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + dir * excess)
                            val vn = p0.velocity.dot(dir)
                            if (vn < 0f) p0.velocity -= dir * vn
                        }
                    }
                }
                "SpringConstraint" -> {
                    val (p0, pos0) = resolveConstraintEndpoint(c.attachment0, c.part0)
                    val (p1, pos1) = resolveConstraintEndpoint(c.attachment1, c.part1)
                    if (p0 == null || p1 == null) continue
                    val delta = pos1 - pos0
                    val dist = delta.length().coerceAtLeast(0.001f)
                    val dir = delta / dist
                    val displacement = dist - c.springFreeLength
                    val relVel = (p1.velocity - p0.velocity).dot(dir)
                    val forceMag = displacement * c.springStiffness + relVel * c.springDamping
                    val forceVec = dir * forceMag
                    if (!p1.anchored) {
                        val mass1 = PhysicsDynamicsSolver.partMass(p1).coerceAtLeast(1f)
                        p1.velocity -= forceVec * (dt / mass1)
                    }
                    if (!p0.anchored) {
                        val mass0 = PhysicsDynamicsSolver.partMass(p0).coerceAtLeast(1f)
                        p0.velocity += forceVec * (dt / mass0)
                    }
                }
                "RigidConstraint" -> {
                    val a0 = c.attachment0 ?: continue
                    val a1 = c.attachment1 ?: continue
                    val p0 = a0.parent?.takeIf { it.isBasePart } ?: c.part0 ?: continue
                    val p1 = a1.parent?.takeIf { it.isBasePart } ?: c.part1 ?: continue
                    val rel = a0.cframe * a1.cframe.inverse()
                    if (!p1.anchored) {
                        p1.cframe = p0.cframe * rel
                        p1.velocity = p0.velocity
                        p1.rotVelocity = p0.rotVelocity
                    } else if (!p0.anchored) {
                        p0.cframe = p1.cframe * rel.inverse()
                        p0.velocity = p1.velocity
                        p0.rotVelocity = p1.rotVelocity
                    }
                }
                "PlaneConstraint" -> {
                    val a0 = c.attachment0 ?: continue
                    val a1 = c.attachment1 ?: continue
                    val p0 = a0.parent?.takeIf { it.isBasePart } ?: c.part0 ?: continue
                    val p1 = a1.parent?.takeIf { it.isBasePart } ?: c.part1 ?: continue
                    val a0Cf = a0.resolveWorldCFrame()
                    val planeNormal = a0Cf.rightVector.normalized()
                    val diff = a1.resolveWorldCFrame().position - a0Cf.position
                    val offsetN = diff.dot(planeNormal)
                    if (!p1.anchored) {
                        p1.cframe = p1.cframe.copy(position = p1.cframe.position - planeNormal * offsetN)
                        val vn = p1.velocity.dot(planeNormal)
                        p1.velocity -= planeNormal * vn
                    } else if (!p0.anchored) {
                        p0.cframe = p0.cframe.copy(position = p0.cframe.position + planeNormal * offsetN)
                        val vn = p0.velocity.dot(planeNormal)
                        p0.velocity -= planeNormal * vn
                    }
                }
                "RodConstraint" -> {
                    val (p0, pos0) = resolveConstraintEndpoint(c.attachment0, c.part0)
                    val (p1, pos1) = resolveConstraintEndpoint(c.attachment1, c.part1)
                    if (p0 == null || p1 == null) continue
                    val delta = pos1 - pos0
                    val dist = delta.length().coerceAtLeast(1e-4f)
                    val dir = delta / dist
                    val err = dist - c.ropeLength
                    if (!p0.anchored && !p1.anchored) {
                        val m0 = PhysicsDynamicsSolver.partMass(p0)
                        val m1 = PhysicsDynamicsSolver.partMass(p1)
                        val tot = m0 + m1
                        p0.cframe = p0.cframe.copy(position = p0.cframe.position + dir * (err * m1 / tot))
                        p1.cframe = p1.cframe.copy(position = p1.cframe.position - dir * (err * m0 / tot))
                        val relV = (p1.velocity - p0.velocity).dot(dir)
                        p0.velocity += dir * (relV * m1 / tot)
                        p1.velocity -= dir * (relV * m0 / tot)
                    } else if (!p1.anchored) {
                        p1.cframe = p1.cframe.copy(position = p1.cframe.position - dir * err)
                        p1.velocity -= dir * p1.velocity.dot(dir)
                    } else if (!p0.anchored) {
                        p0.cframe = p0.cframe.copy(position = p0.cframe.position + dir * err)
                        p0.velocity -= dir * p0.velocity.dot(dir)
                    }
                }
                "TorsionSpringConstraint" -> {
                    val a0 = c.attachment0
                    val a1 = c.attachment1
                    val p0 = a0?.parent?.takeIf { it.isBasePart } ?: c.part0 ?: continue
                    val p1 = a1?.parent?.takeIf { it.isBasePart } ?: c.part1 ?: continue
                    val axis = (a0?.resolveWorldCFrame() ?: p0.cframe).rightVector.normalized()
                    val v0 = (a0?.resolveWorldCFrame() ?: p0.cframe).upVector.normalized()
                    val v1 = (a1?.resolveWorldCFrame() ?: p1.cframe).upVector.normalized()
                    val sinA = v0.cross(v1).dot(axis)
                    val cosA = v0.dot(v1)
                    val curAngleDeg = Math.toDegrees(kotlin.math.atan2(sinA.toDouble(), cosA.toDouble())).toFloat()
                    val errRad = Math.toRadians((c.restAngle - curAngleDeg).toDouble()).toFloat()
                    val relW = (p1.rotVelocity - p0.rotVelocity).dot(axis)
                    val torqueMag = (errRad * c.torsionStiffness - relW * c.torsionDamping).coerceIn(-c.motorMaxTorque, c.motorMaxTorque)
                    val torqueV = axis * (torqueMag * dt)
                    if (!p1.anchored) p1.rotVelocity += PhysicsDynamicsSolver.applyWorldAngularImpulse(p1, torqueV)
                    if (!p0.anchored) p0.rotVelocity -= PhysicsDynamicsSolver.applyWorldAngularImpulse(p0, torqueV)
                }
                "UniversalConstraint" -> {
                    val (p0, pos0) = resolveConstraintEndpoint(c.attachment0, c.part0)
                    val (p1, pos1) = resolveConstraintEndpoint(c.attachment1, c.part1)
                    if (p0 == null || p1 == null) continue
                    val delta = pos1 - pos0
                    if (delta.lengthSq() > 1e-6f) {
                        if (!p1.anchored && !p0.anchored) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + delta * 0.5f)
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - delta * 0.5f)
                        } else if (!p1.anchored) {
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - delta)
                        } else if (!p0.anchored) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + delta)
                        }
                    }
                    if (!p1.anchored) {
                        val cf0 = c.attachment0?.resolveWorldCFrame() ?: p0.cframe
                        val cf1 = c.attachment1?.resolveWorldCFrame() ?: p1.cframe
                        val corrAxis = cf1.upVector.cross(cf0.lookVector)
                        if (corrAxis.lengthSq() > 1e-4f) {
                            val twistN = cf1.rightVector.normalized()
                            val twistProj = corrAxis.dot(twistN)
                            p1.rotVelocity += twistN * (twistProj * dt * 12f)
                        }
                    }
                }
                "LineForce" -> {
                    val (p0, pos0) = resolveConstraintEndpoint(c.attachment0, c.part0)
                    val (p1, pos1) = resolveConstraintEndpoint(c.attachment1, c.part1)
                    if (p0 == null || p1 == null) continue
                    val delta = pos1 - pos0
                    val dist = delta.length().coerceAtLeast(0.1f)
                    val dir = delta / dist
                    val mag = if (c.inverseSquareLaw) c.lineForceMagnitude / (dist * dist) else c.lineForceMagnitude
                    val fVec = dir * mag.coerceIn(-c.maxForce.length(), c.maxForce.length())
                    if (!p0.anchored) {
                        val m0 = PhysicsDynamicsSolver.partMass(p0).coerceAtLeast(0.5f)
                        p0.velocity += fVec * (dt / m0)
                    }
                    if (!p1.anchored) {
                        val m1 = PhysicsDynamicsSolver.partMass(p1).coerceAtLeast(0.5f)
                        p1.velocity -= fVec * (dt / m1)
                    }
                }
                "LinearVelocity", "BodyVelocity" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = PhysicsDynamicsSolver.partMass(host).coerceAtLeast(0.5f)
                        val alpha = (dt * 10f).coerceIn(0f, 1f)
                        val relFrame = resolveRelativeFrame(c, host)
                        val targetVel = if (c.className == "LinearVelocity") {
                            when {
                                c.velocityConstraintMode.equals("Line", ignoreCase = true) -> {
                                    val dir = relFrame.vectorToWorldSpace(c.lineDirection).normalized()
                                    val speed = c.moverVelocity.x.let { if (abs(it) > 1e-4f) it else c.maxVelocity }
                                    val along = dir * speed
                                    val perp = host.velocity - dir * host.velocity.dot(dir)
                                    along + perp
                                }
                                c.velocityConstraintMode.equals("Plane", ignoreCase = true) -> {
                                    val t = relFrame.vectorToWorldSpace(c.planeTangent).normalized()
                                    val b = relFrame.vectorToWorldSpace(c.planeBinormal).normalized()
                                    val n = t.cross(b).normalized()
                                    val planeDesired = t * c.moverVelocity.x + b * c.moverVelocity.z
                                    val normalKeep = n * host.velocity.dot(n)
                                    planeDesired + normalKeep
                                }
                                else -> relFrame.vectorToWorldSpace(c.moverVelocity)
                            }
                        } else c.moverVelocity
                        val desiredDelta = (targetVel - host.velocity) * alpha
                        host.velocity += clampVecByMaxForce(desiredDelta, c.maxForce, dt, mass)
                    }
                }
                "BodyForce" -> {
                    val host = c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = PhysicsDynamicsSolver.partMass(host).coerceAtLeast(0.5f)
                        host.velocity += c.moverForce * (dt / mass)
                    }
                }
                "VectorForce" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = PhysicsDynamicsSolver.partMass(host).coerceAtLeast(0.5f)
                        val localF = if (c.forceVec.lengthSq() > 1e-6f) c.forceVec else c.moverForce
                        val worldForce = resolveRelativeFrame(c, host).vectorToWorldSpace(localF)
                        host.velocity += worldForce * (dt / mass)
                        if (!c.applyAtCenterOfMass && c.attachment0 != null) {
                            val r = c.attachment0!!.resolveWorldCFrame().position - host.cframe.position
                            host.rotVelocity += PhysicsDynamicsSolver.applyWorldAngularImpulse(host, r.cross(worldForce) * dt, mass)
                        }
                    }
                }
                "Torque" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = PhysicsDynamicsSolver.partMass(host).coerceAtLeast(0.5f)
                        val worldTorque = resolveRelativeFrame(c, host).vectorToWorldSpace(c.torqueVec)
                        host.rotVelocity += PhysicsDynamicsSolver.applyWorldAngularImpulse(host, worldTorque * dt, mass)
                    }
                }
                "AngularVelocity" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val targetW = if (c.angularVelocityVec.lengthSq() > 1e-6f) {
                            resolveRelativeFrame(c, host).vectorToWorldSpace(c.angularVelocityVec)
                        } else {
                            (c.attachment0?.resolveWorldCFrame() ?: host.cframe).rightVector * c.angularVelocityScalar
                        }
                        val mass = PhysicsDynamicsSolver.partMass(host).coerceAtLeast(0.5f)
                        val diff = targetW - host.rotVelocity
                        val diffLen = diff.length()
                        if (diffLen > 1e-4f) {
                            val iDiag = PhysicsDynamicsSolver.localPrincipalInertia(host, mass)
                            val avgI = ((iDiag.x + iDiag.y + iDiag.z) / 3f).coerceAtLeast(0.05f)
                            val maxDw = (c.motorMaxTorque * dt / avgI).coerceAtLeast(0.05f)
                            val stepW = (diffLen * (dt * 12f).coerceIn(0f, 1f)).coerceAtMost(maxDw)
                            host.rotVelocity += (diff / diffLen) * stepW
                        }
                    }
                }
                "AlignPosition" -> {
                    val p0 = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    val p1 = c.attachment1?.parent?.takeIf { it.isBasePart }
                    val pos0 = c.attachment0?.resolveWorldCFrame()?.position ?: p0.cframe.position
                    val targetPos = c.attachment1?.resolveWorldCFrame()?.position ?: c.moverTargetPos
                    if (!c.alignOneAttachment && p1 != null && !p0.anchored && !p1.anchored) {
                        val diff = targetPos - pos0
                        if (c.rigidityEnabled) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + diff * 0.5f)
                            p1.cframe = p1.cframe.copy(position = p1.cframe.position - diff * 0.5f)
                        } else {
                            val m0 = PhysicsDynamicsSolver.partMass(p0)
                            val m1 = PhysicsDynamicsSolver.partMass(p1)
                            val desired0 = (diff * (c.responsiveness.coerceIn(1f, 30f) * 0.5f)) - p0.velocity
                            val desired1 = (-diff * (c.responsiveness.coerceIn(1f, 30f) * 0.5f)) - p1.velocity
                            p0.velocity += clampVecByMaxForce(desired0, c.maxForce, dt, m0)
                            p1.velocity += clampVecByMaxForce(desired1, c.maxForce, dt, m1)
                        }
                    } else if (!p0.anchored) {
                        if (c.rigidityEnabled) {
                            p0.cframe = p0.cframe.copy(position = p0.cframe.position + (targetPos - pos0))
                            p0.velocity = Vec3.ZERO
                        } else {
                            val mass = PhysicsDynamicsSolver.partMass(p0).coerceAtLeast(0.5f)
                            val diff = targetPos - pos0
                            val desiredDelta = (diff * c.responsiveness.coerceIn(1f, 30f)) - p0.velocity
                            p0.velocity += clampVecByMaxForce(desiredDelta, c.maxForce, dt, mass)
                        }
                    } else if (p1 != null && !p1.anchored) {
                        val mass = PhysicsDynamicsSolver.partMass(p1).coerceAtLeast(0.5f)
                        val diff = pos0 - targetPos
                        val desiredDelta = (diff * c.responsiveness.coerceIn(1f, 30f)) - p1.velocity
                        p1.velocity += clampVecByMaxForce(desiredDelta, c.maxForce, dt, mass)
                    }
                }
                "AlignOrientation" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    val targetCf = c.attachment1?.resolveWorldCFrame() ?: c.moverTargetCFrame
                    val targetHost = if (!host.anchored) host else c.attachment1?.parent?.takeIf { it.isBasePart && !it.anchored }
                    if (targetHost != null) {
                        val desiredCf = if (targetHost === host) targetCf else (c.attachment0?.resolveWorldCFrame() ?: host.cframe)
                        val alpha = if (c.rigidityEnabled) 1f else (dt * c.responsiveness * 0.5f).coerceIn(0f, 1f)
                        targetHost.cframe = LuauTweenHelper.lerpCFrame(
                            targetHost.cframe,
                            desiredCf.copy(position = targetHost.cframe.position),
                            alpha
                        )
                    }
                }
                "BodyGyro" -> {
                    val host = c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mt = c.maxForce
                        if (mt.x > 0.001f || mt.y > 0.001f || mt.z > 0.001f) {
                            val stiffness = (c.springStiffness / 3000f).coerceIn(0.1f, 8f)
                            val alpha = (dt * 12f * stiffness).coerceIn(0f, 1f)
                            val curCf = host.cframe
                            val tgtCf = c.moverTargetCFrame
                            val fullLerped = LuauTweenHelper.lerpCFrame(curCf, tgtCf.copy(position = curCf.position), alpha)
                            val (cx, cy, cz) = curCf.toEulerAnglesXYZ()
                            val (lx, ly, lz) = fullLerped.toEulerAnglesXYZ()
                            val ax = if (mt.x > 0.001f) lx else cx
                            val ay = if (mt.y > 0.001f) ly else cy
                            val az = if (mt.z > 0.001f) lz else cz
                            host.cframe = CFrame.fromTranslation(curCf.position.x, curCf.position.y, curCf.position.z) *
                                CFrame.fromAnglesXYZ(ax, ay, az)
                            val damp = (1f - (dt * (c.springDamping / 500f).coerceIn(0.5f, 8f))).coerceIn(0f, 1f)
                            host.rotVelocity = Vec3(
                                if (mt.x > 0.001f) host.rotVelocity.x * damp else host.rotVelocity.x,
                                if (mt.y > 0.001f) host.rotVelocity.y * damp else host.rotVelocity.y,
                                if (mt.z > 0.001f) host.rotVelocity.z * damp else host.rotVelocity.z
                            )
                        }
                    }
                }
                "BodyPosition" -> {
                    val host = c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = PhysicsDynamicsSolver.partMass(host).coerceAtLeast(0.5f)
                        val diff = c.moverTargetPos - host.cframe.position
                        val gain = (c.springStiffness / (mass * 250f)).coerceIn(2f, 40f)
                        val damp = (c.springDamping / (mass * 120f)).coerceIn(0.5f, 12f)
                        val desiredDelta = diff * gain - host.velocity * (damp * dt * 10f).coerceIn(0f, 1f)
                        host.velocity += clampVecByMaxForce(desiredDelta, c.maxForce, dt, mass)
                    }
                }
                "BodyAngularVelocity" -> {
                    val host = c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = PhysicsDynamicsSolver.partMass(host).coerceAtLeast(0.5f)
                        val mt = c.maxForce
                        val targetW = c.angularVelocityVec
                        val alpha = (dt * (c.springStiffness / 125f).coerceIn(2f, 30f)).coerceIn(0f, 1f)
                        val iDiag = PhysicsDynamicsSolver.localPrincipalInertia(host, mass)
                        val avgI = ((iDiag.x + iDiag.y + iDiag.z) / 3f).coerceAtLeast(0.05f)
                        val diff = (targetW - host.rotVelocity) * alpha
                        host.rotVelocity += clampVecByMaxForce(diff, mt, dt, avgI)
                    }
                }
            }
        }
    }
}
