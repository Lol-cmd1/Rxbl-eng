package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DracoAndCsgDecoder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class AvatarLimbRender(
    val cframe: CFrame,
    val size: Vec3,
    val color: Color3,
    val shape: PartShape = PartShape.Block,
    val isHead: Boolean = false,
    val textureId: String = "",
    val meshKey: String? = null
)

/**
 * Rigid-body integration, terrain collision, analytic primitive sphere/OBB contacts, and PGS manifold solving.
 */
internal object PhysicsDynamicsSolver {

    fun isTerrainVoxelProxy(part: RbxInstance, place: RbxPlace): Boolean =
        part.name == "TerrainVoxel" && part.parent?.className == "Terrain" && place.terrainVoxelEngine.hasVoxels

    fun isWaterVolume(part: RbxInstance, place: RbxPlace): Boolean =
        part.material == RbxMaterial.Water && !part.canCollide && !isTerrainVoxelProxy(part, place)

    fun worldHalfExtentsInto(part: RbxInstance, out: FloatArray) {
        val hx = part.size.x * 0.5f
        val hy = part.size.y * 0.5f
        val hz = part.size.z * 0.5f
        val cf = part.cframe
        out[0] = abs(cf.r00) * hx + abs(cf.r01) * hy + abs(cf.r02) * hz
        out[1] = abs(cf.r10) * hx + abs(cf.r11) * hy + abs(cf.r12) * hz
        out[2] = abs(cf.r20) * hx + abs(cf.r21) * hy + abs(cf.r22) * hz
    }

    fun partMass(part: RbxInstance): Float =
        (part.size.x * part.size.y * part.size.z * part.density).coerceIn(0.25f, 1_000_000f)

    fun localPrincipalInertia(part: RbxInstance, mass: Float): Vec3 {
        val sx = part.size.x.coerceAtLeast(0.1f)
        val sy = part.size.y.coerceAtLeast(0.1f)
        val sz = part.size.z.coerceAtLeast(0.1f)
        return when (part.shape) {
            PartShape.Ball -> {
                val r = min(sx, min(sy, sz)) * 0.5f
                val i = (0.4f * mass * r * r).coerceAtLeast(0.02f)
                Vec3(i, i, i)
            }
            PartShape.Cylinder -> {
                val r = min(sy, sz) * 0.5f
                val ix = (0.5f * mass * r * r).coerceAtLeast(0.02f)
                val iyz = (mass * (3f * r * r + sx * sx) / 12f).coerceAtLeast(0.02f)
                Vec3(ix, iyz, iyz)
            }
            else -> Vec3(
                (mass * (sy * sy + sz * sz) / 12f).coerceAtLeast(0.02f),
                (mass * (sx * sx + sz * sz) / 12f).coerceAtLeast(0.02f),
                (mass * (sx * sx + sy * sy) / 12f).coerceAtLeast(0.02f)
            )
        }
    }

    fun applyWorldAngularImpulse(
        part: RbxInstance,
        worldAngularImpulse: Vec3,
        mass: Float = partMass(part)
    ): Vec3 {
        val iDiag = localPrincipalInertia(part, mass)
        val localImp = part.cframe.vectorToObjectSpace(worldAngularImpulse)
        val localDw = Vec3(localImp.x / iDiag.x, localImp.y / iDiag.y, localImp.z / iDiag.z)
        return part.cframe.vectorToWorldSpace(localDw)
    }

    fun angularEffectiveTerm(part: RbxInstance, r: Vec3, dir: Vec3, mass: Float): Float {
        val rxn = r.cross(dir)
        return applyWorldAngularImpulse(part, rxn, mass).cross(r).dot(dir)
    }

    fun rotateLocalToWorld(cf: CFrame, v: Vec3): Vec3 = Vec3(
        cf.r00 * v.x + cf.r01 * v.y + cf.r02 * v.z,
        cf.r10 * v.x + cf.r11 * v.y + cf.r12 * v.z,
        cf.r20 * v.x + cf.r21 * v.y + cf.r22 * v.z
    )

    fun findOverlappingWater(pos: Vec3, parts: List<RbxInstance>, waterIndices: List<Int>): RbxInstance? {
        if (waterIndices.isEmpty()) return null
        for (i in waterIndices.indices) {
            val p = parts[waterIndices[i]]
            val local = p.cframe.pointToObjectSpace(pos)
            val half = p.size * 0.5f
            if (abs(local.x) <= half.x + 0.5f &&
                abs(local.z) <= half.z + 0.5f &&
                local.y >= -half.y - 1.2f &&
                local.y <= half.y + 0.8f
            ) {
                return p
            }
        }
        return null
    }

    fun stepDynamicIntegrate(
        place: RbxPlace,
        part: RbxInstance,
        dt: Float,
        grav: Float,
        allParts: List<RbxInstance>,
        waterIndices: List<Int>
    ) {
        val water = findOverlappingWater(part.cframe.position, allParts, waterIndices)
        val inTerrainWater = water == null && place.terrainVoxelEngine.hasVoxels &&
            place.terrainVoxelEngine.sampleMaterialAt(part.cframe.position) == RbxMaterial.Water
        if (water != null || inTerrainWater) {
            val waterTop = water?.let { it.cframe.position.y + it.size.y * 0.5f } ?: (part.cframe.position.y + 2f)
            val sub = ((waterTop - (part.cframe.position.y - part.size.y * 0.5f)) / part.size.y.coerceAtLeast(0.5f)).coerceIn(0f, 1.5f)
            val netGravity = grav * (1f - sub * 1.35f) * 0.55f
            part.velocity = (part.velocity + Vec3(0f, -netGravity * dt, 0f)) * 0.94f
            part.rotVelocity *= 0.92f
        } else {
            part.velocity += Vec3(0f, -grav * 0.65f * dt, 0f)
            if (part.enableFluidForces) {
                val speed = part.velocity.length()
                val area = max(0.5f, (part.size.x * part.size.y + part.size.y * part.size.z + part.size.x * part.size.z) * 0.33f)
                val dragDecel = (0.008f * area * speed / partMass(part).coerceAtLeast(0.5f)).coerceAtMost(0.25f)
                part.velocity *= (1f - dragDecel)
            }
            part.rotVelocity *= 0.985f
        }

        val wMag = part.rotVelocity.length()
        if (wMag > 55f) {
            part.rotVelocity = part.rotVelocity * (55f / wMag)
        }

        val nextPos = part.cframe.position + part.velocity * dt
        val updatedCf = if (wMag > 1e-5f) {
            val rotStep = CFrame.fromAxisAngle(part.rotVelocity / wMag, wMag * dt)
            (rotStep * part.cframe).copy(position = nextPos).orthonormalize()
        } else {
            part.cframe.copy(position = nextPos)
        }
        part.cframe = updatedCf
    }

    fun resolveDynamicVsTerrain(place: RbxPlace, part: RbxInstance, massP: Float) {
        if (!place.terrainVoxelEngine.hasVoxels) return
        val terrainInst = place.workspace.findFirstChildOfClass("Terrain")
        if (terrainInst != null && (!terrainInst.canCollide || !place.areCollisionGroupsCollidable(part.collisionGroup, terrainInst.collisionGroup))) {
            return
        }

        val half = part.size * 0.5f
        val rCenter = min(half.x, min(half.y, half.z))
        if (part.shape == PartShape.Ball) {
            val push = place.terrainVoxelEngine.collideSphere(part.cframe.position, rCenter) ?: return
            val len = push.length()
            if (len <= 1e-5f) return
            val normal = push / len
            val contact = part.cframe.position - normal * rCenter
            resolveSingleBodyContactImpulse(part, massP, normal, len, contact, part.restitution, part.friction)
            return
        }

        val rCorner = (rCenter * 0.25f).coerceIn(0.15f, 0.8f)
        var maxPen = 0f
        var bestPush = Vec3.ZERO
        var bestContact = part.cframe.position

        place.terrainVoxelEngine.collideSphere(part.cframe.position, rCenter)?.let { push ->
            val len = push.length()
            if (len > maxPen) {
                maxPen = len
                bestPush = push
                bestContact = part.cframe.position - (push / len.coerceAtLeast(1e-5f)) * rCenter
            }
        }

        val sx = (half.x - rCorner).coerceAtLeast(0.05f)
        val sy = (half.y - rCorner).coerceAtLeast(0.05f)
        val sz = (half.z - rCorner).coerceAtLeast(0.05f)
        for (ix in -1..1 step 2) {
            for (iy in -1..1 step 2) {
                for (iz in -1..1 step 2) {
                    val cornerWorld = part.cframe.pointToWorldSpace(Vec3(ix * sx, iy * sy, iz * sz))
                    val push = place.terrainVoxelEngine.collideSphere(cornerWorld, rCorner) ?: continue
                    val len = push.length()
                    if (len > maxPen) {
                        maxPen = len
                        bestPush = push
                        bestContact = cornerWorld - (push / len.coerceAtLeast(1e-5f)) * rCorner
                    }
                }
            }
        }

        if (maxPen > 1e-5f) {
            resolveSingleBodyContactImpulse(part, massP, bestPush / maxPen, maxPen, bestContact, part.restitution, part.friction)
        }
    }

    fun resolveSingleBodyContactImpulse(
        part: RbxInstance,
        massP: Float,
        normal: Vec3,
        pen: Float,
        contactWorld: Vec3,
        rest: Float,
        fric: Float
    ) {
        val corr = (pen - 0.002f).coerceAtLeast(0f) * 0.85f
        if (corr > 0f) {
            part.cframe = part.cframe.copy(position = part.cframe.position + normal * corr)
        }
        val rA = contactWorld - part.cframe.position
        val vContact = part.velocity + part.rotVelocity.cross(rA)
        val vn = vContact.dot(normal)
        if (vn >= 0f) return

        val effectiveRest = if (-vn > 2.8f) rest.coerceIn(0.05f, 0.85f) else 0f
        val denomN = (1f / massP) + angularEffectiveTerm(part, rA, normal, massP)
        val jn = -(1f + effectiveRest) * vn / denomN.coerceAtLeast(1e-4f)
        val impN = normal * jn
        part.velocity += impN / massP
        part.rotVelocity += applyWorldAngularImpulse(part, rA.cross(impN), massP)

        val vAfter = part.velocity + part.rotVelocity.cross(rA)
        val tangent = vAfter - normal * vAfter.dot(normal)
        if (tangent.lengthSq() > 1e-5f) {
            val tDir = tangent.normalized()
            val denomT = (1f / massP) + angularEffectiveTerm(part, rA, tDir, massP)
            val jt = (-tangent.dot(tDir) / denomT.coerceAtLeast(1e-4f)).coerceIn(-jn * fric, jn * fric)
            val impT = tDir * jt
            part.velocity += impT / massP
            part.rotVelocity += applyWorldAngularImpulse(part, rA.cross(impT), massP)
        }

        if (normal.y > 0.7f && part.velocity.lengthSq() < 0.04f && part.rotVelocity.lengthSq() < 0.05f) {
            part.velocity = Vec3(part.velocity.x * 0.75f, part.velocity.y.coerceAtLeast(0f), part.velocity.z * 0.75f)
            part.rotVelocity *= 0.65f
        }
    }

    fun collideSphereWithPart(sphereWorld: Vec3, radius: Float, part: RbxInstance): Vec3? {
        val local = part.cframe.pointToObjectSpace(sphereWorld)
        if (part.className == "UnionOperation" || part.className == "IntersectOperation") {
            val hulls = part.resolvePhysicsHulls()
            if (hulls.isNotEmpty()) {
                val pushLocal = DracoAndCsgDecoder.collideSphereWithHullsLocal(local, radius, hulls)
                return pushLocal?.let { rotateLocalToWorld(part.cframe, it) }
            }
        }
        val half = part.size * 0.5f

        return when (part.shape) {
            PartShape.Ball -> {
                val rPart = min(half.x, min(half.y, half.z))
                val distSq = local.lengthSq()
                val sumR = radius + rPart
                if (distSq < sumR * sumR && distSq > 1e-6f) {
                    val dist = sqrt(distSq)
                    val pushLocal = local * ((sumR - dist) / dist)
                    rotateLocalToWorld(part.cframe, pushLocal)
                } else null
            }
            PartShape.Wedge -> {
                if (abs(local.x) > half.x + radius || abs(local.z) > half.z + radius ||
                    local.y < -half.y - radius || local.y > half.y + radius
                ) {
                    return null
                }
                val sy = part.size.y.coerceAtLeast(0.01f)
                val sz = part.size.z.coerceAtLeast(0.01f)
                val cx = local.x.coerceIn(-half.x, half.x)
                val ly = local.y
                val lz = local.z

                // 2D right triangle in (y, z): A=(-hy,-hz), B=(-hy,+hz), C=(+hy,+hz)
                // Slope plane AC outward normal in (y, z) is (sz, -sy).
                val slopeSigned = (ly + half.y) * sz - (lz + half.z) * sy
                val insideTri = ly >= -half.y && lz <= half.z && slopeSigned <= 0f

                if (insideTri && abs(local.x) <= half.x) {
                    // Sphere center is inside the wedge prism: push out along nearest face
                    val slopeLen = sqrt(sy * sy + sz * sz)
                    val dSlope = -slopeSigned / slopeLen
                    val dBottom = ly + half.y
                    val dBack = half.z - lz
                    val dSide = half.x - abs(local.x)
                    val pushLocal = when {
                        dSlope <= dBottom && dSlope <= dBack && dSlope <= dSide -> {
                            val ny = sz / slopeLen
                            val nz = -sy / slopeLen
                            Vec3(0f, ny * (dSlope + radius), nz * (dSlope + radius))
                        }
                        dBottom <= dBack && dBottom <= dSide -> Vec3(0f, -(dBottom + radius), 0f)
                        dBack <= dSide -> Vec3(0f, 0f, dBack + radius)
                        else -> Vec3((if (local.x >= 0f) 1f else -1f) * (dSide + radius), 0f, 0f)
                    }
                    return rotateLocalToWorld(part.cframe, pushLocal)
                }

                // Closest point on triangle (y, z)
                val cy: Float
                val cz: Float
                if (insideTri) {
                    cy = ly
                    cz = lz
                } else {
                    // Candidate 1: bottom edge AB (y = -hy, z in [-hz, hz])
                    val abY = -half.y
                    val abZ = lz.coerceIn(-half.z, half.z)
                    val dAb = (ly - abY) * (ly - abY) + (lz - abZ) * (lz - abZ)

                    // Candidate 2: back edge BC (z = +hz, y in [-hy, hy])
                    val bcY = ly.coerceIn(-half.y, half.y)
                    val bcZ = half.z
                    val dBc = (ly - bcY) * (ly - bcY) + (lz - bcZ) * (lz - bcZ)

                    // Candidate 3: slope edge CA (-hy,-hz) -> (+hy,+hz)
                    val t = (((ly + half.y) * sy + (lz + half.z) * sz) / (sy * sy + sz * sz)).coerceIn(0f, 1f)
                    val caY = -half.y + t * sy
                    val caZ = -half.z + t * sz
                    val dCa = (ly - caY) * (ly - caY) + (lz - caZ) * (lz - caZ)

                    if (dCa <= dAb && dCa <= dBc) {
                        cy = caY; cz = caZ
                    } else if (dAb <= dBc) {
                        cy = abY; cz = abZ
                    } else {
                        cy = bcY; cz = bcZ
                    }
                }

                val closest = Vec3(cx, cy, cz)
                val diff = local - closest
                val distSq = diff.lengthSq()
                if (distSq >= radius * radius) return null
                val pushLocal = if (distSq > 1e-6f) {
                    val d = sqrt(distSq)
                    diff * ((radius - d) / d)
                } else {
                    val slopeLen = sqrt(sy * sy + sz * sz)
                    Vec3(0f, (sz / slopeLen) * radius, (-sy / slopeLen) * radius)
                }
                rotateLocalToWorld(part.cframe, pushLocal)
            }
            else -> {
                val cx = local.x.coerceIn(-half.x, half.x)
                val cy = local.y.coerceIn(-half.y, half.y)
                val cz = local.z.coerceIn(-half.z, half.z)
                val closest = Vec3(cx, cy, cz)
                val diff = local - closest
                val distSq = diff.lengthSq()
                if (distSq >= radius * radius) return null

                val pushLocal = if (distSq > 1e-6f) {
                    val d = sqrt(distSq)
                    diff * ((radius - d) / d)
                } else {
                    val px = half.x - abs(local.x)
                    val py = half.y - abs(local.y)
                    val pz = half.z - abs(local.z)
                    when {
                        py <= px && py <= pz -> Vec3(0f, (if (local.y >= 0f) 1f else -1f) * (py + radius), 0f)
                        px <= pz -> Vec3((if (local.x >= 0f) 1f else -1f) * (px + radius), 0f, 0f)
                        else -> Vec3(0f, 0f, (if (local.z >= 0f) 1f else -1f) * (pz + radius))
                    }
                }
                rotateLocalToWorld(part.cframe, pushLocal)
            }
        }
    }

    fun solveDynamicCollisionsPgs(
        place: RbxPlace,
        allParts: List<RbxInstance>,
        dynamicIndices: List<Int>,
        rigPartIds: Set<String>?,
        halfExtScratch: FloatArray,
        solverManifolds: ArrayList<PhysicsContactManifold>,
        queryAabbParts: (Float, Float, Float, Float, Float, Float) -> ArrayList<RbxInstance>,
        isNoCollisionPair: (RbxInstance, RbxInstance) -> Boolean
    ) {
        if (dynamicIndices.isEmpty()) return
        solverManifolds.clear()

        for (d in dynamicIndices.indices) {
            val part = allParts[dynamicIndices[d]]
            if (!part.canCollide) continue
            val massP = partMass(part)

            resolveDynamicVsTerrain(place, part, massP)

            worldHalfExtentsInto(part, halfExtScratch)
            val pPos = part.cframe.position
            val nearby = queryAabbParts(
                pPos.x, pPos.y, pPos.z,
                halfExtScratch[0] + 1f, halfExtScratch[1] + 1f, halfExtScratch[2] + 1f
            )

            for (n in nearby.indices) {
                val other = nearby[n]
                if (other === part || !other.canCollide || isTerrainVoxelProxy(other, place)) continue
                if (rigPartIds != null && other.id in rigPartIds) continue
                if (!other.anchored && part.id >= other.id) continue
                if (!place.areCollisionGroupsCollidable(part.collisionGroup, other.collisionGroup)) continue
                if (isNoCollisionPair(part, other)) continue

                val posP = part.cframe.position
                val posO = other.cframe.position

                var normal: Vec3
                var pen: Float
                var contactWorld: Vec3

                if (part.shape == PartShape.Ball && other.shape == PartShape.Ball) {
                    val rP = min(part.size.x, min(part.size.y, part.size.z)) * 0.5f
                    val rO = min(other.size.x, min(other.size.y, other.size.z)) * 0.5f
                    val delta = posP - posO
                    val dist = delta.length()
                    pen = (rP + rO) - dist
                    if (pen <= 0f) continue
                    normal = if (dist > 1e-4f) delta / dist else Vec3.UP
                    contactWorld = posO + normal * rO
                } else if (part.shape == PartShape.Ball) {
                    val rP = min(part.size.x, min(part.size.y, part.size.z)) * 0.5f
                    val push = collideSphereWithPart(posP, rP, other) ?: continue
                    val len = push.length()
                    if (len <= 1e-5f) continue
                    normal = push / len
                    pen = len
                    contactWorld = posP - normal * rP
                } else if (other.shape == PartShape.Ball) {
                    val rO = min(other.size.x, min(other.size.y, other.size.z)) * 0.5f
                    val pushOther = collideSphereWithPart(posO, rO, part) ?: continue
                    val len = pushOther.length()
                    if (len <= 1e-5f) continue
                    normal = -(pushOther / len)
                    pen = len
                    contactWorld = posO + normal * rO
                } else {
                    val hullsA = if (part.className == "UnionOperation" || part.className == "IntersectOperation") {
                        part.resolvePhysicsHulls()
                    } else emptyList()
                    val hullsB = if (other.className == "UnionOperation" || other.className == "IntersectOperation") {
                        other.resolvePhysicsHulls()
                    } else emptyList()

                    if (hullsA.isNotEmpty() && hullsB.isNotEmpty()) {
                        val gjkHit = PhysicsPgsAndIk.testConvexHullsGjkEpa(part.cframe, hullsA[0], other.cframe, hullsB[0]) ?: continue
                        normal = gjkHit.first
                        pen = gjkHit.second
                        contactWorld = gjkHit.third
                    } else if (hullsB.isNotEmpty()) {
                        val rCorner = min(part.size.x, min(part.size.y, part.size.z)) * 0.25f
                        val pushCenter = collideSphereWithPart(posP, rCorner, other) ?: continue
                        val len = pushCenter.length()
                        if (len <= 1e-5f) continue
                        normal = pushCenter / len
                        pen = len
                        contactWorld = posP - normal * rCorner
                    } else {
                        val satHit = PhysicsPgsAndIk.testObbSat(part, other) ?: continue
                        normal = satHit.first
                        pen = satHit.second
                        contactWorld = satHit.third
                    }
                }

                val rest = min(part.restitution, other.restitution).coerceIn(0.05f, 0.85f)
                val fric = ((part.friction + other.friction) * 0.5f).coerceIn(0.05f, 0.95f)
                solverManifolds.add(
                    PhysicsContactManifold(
                        bodyA = part,
                        bodyB = other,
                        normal = normal,
                        penetration = pen,
                        contactPoint = contactWorld,
                        restitution = rest,
                        friction = fric
                    )
                )
            }
        }

        if (solverManifolds.isNotEmpty()) {
            PhysicsPgsAndIk.solvePgsManifolds(
                manifolds = solverManifolds,
                iterations = 8,
                massOf = ::partMass,
                angularTerm = ::angularEffectiveTerm,
                applyAngular = ::applyWorldAngularImpulse
            )
        }
    }
}
