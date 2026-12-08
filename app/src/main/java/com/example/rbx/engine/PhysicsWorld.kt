package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.BrickColors
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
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
 * Fixed-timestep Roblox physics & R6 Humanoid controller.
 */
class PhysicsWorld(private val place: RbxPlace) {

    // Avatar state (center of Torso / HumanoidRootPart; feet are at pos.y - 3.0)
    var avatarPos: Vec3 = Vec3(0f, 10f, 0f)
        private set
    var avatarVel: Vec3 = Vec3.ZERO
        private set
    var avatarYawRad: Float = 0f
    var isGrounded: Boolean = false
        private set
    var rigType: AvatarRigType = place.avatarRigType

    var health: Float = 100f
        set(value) {
            val prev = field
            field = value.coerceIn(0f, maxHealth)
            if (field <= 0f && prev > 0f && respawnCooldown <= 0f) {
                respawnCooldown = 1.6f
                onAvatarDied?.invoke()
            }
        }
    var maxHealth: Float = 100f
    var walkSpeed: Float = 18f
    var jumpPower: Float = 52f
    var respawnCooldown: Float = 0f
        private set

    private var walkCycle: Float = 0f
    private var lastFootstepIndex: Int = 0
    private var standingPart: RbxInstance? = null
    private var lastStandingPartCFrame: CFrame? = null
    private val touchCooldowns = HashMap<String, Float>()
    private var simTime: Float = 0f

    var equippedTool: RbxInstance? = null
    private var toolSwingTimer: Float = 0f
    var seatedPart: RbxInstance? = null
        private set
    val isSeated: Boolean get() = seatedPart != null
    var isSwimming: Boolean = false
        private set
    var platformStand: Boolean = false
    var avatarPoseOverrides: Map<String, CFrame> = emptyMap()
    private var ragdollPitch: Float = 0f
    private var ragdollRoll: Float = 0f
    private var seatExitCooldown: Float = 0f
    private var swimCycle: Float = 0f
    private var moveToTarget: Vec3? = null

    fun moveTo(target: Vec3) {
        moveToTarget = target
    }

    fun triggerToolSwing() {
        toolSwingTimer = 0.28f
    }

    fun standUp() {
        if (seatedPart != null) {
            seatedPart = null
            seatExitCooldown = 0.9f
            avatarPos += Vec3(0f, 1.4f, 0f)
        }
    }

    fun teleportAvatarTo(targetPos: Vec3) {
        avatarPos = targetPos
        avatarVel = Vec3.ZERO
        seatedPart = null
        standingPart = null
        lastStandingPartCFrame = null
        seatExitCooldown = 0f
    }

    fun getHumanoidState(): String = when {
        health <= 0f || respawnCooldown > 0f -> "Dead"
        platformStand -> "PlatformStanding"
        isSeated -> "Seated"
        isSwimming -> "Swimming"
        !isGrounded && avatarVel.y > 2f -> "Jumping"
        !isGrounded -> "Freefall"
        avatarVel.x * avatarVel.x + avatarVel.z * avatarVel.z > 0.5f -> "Running"
        else -> "Idle"
    }

    var onPartTouched: ((RbxInstance) -> Unit)? = null
    var onAvatarStep: (() -> Unit)? = null
    var onAvatarJump: (() -> Unit)? = null
    var onAvatarLand: (() -> Unit)? = null
    var onAvatarDied: (() -> Unit)? = null

    private var accumulator: Float = 0f
    private val fixedDt: Float = 1f / 60f

    // 16-stud uniform spatial hash broadphase for fast O(1) collision queries on 10,000+ part places
    private val gridBucketCount = 2048
    private val gridMask = gridBucketCount - 1
    private val invCellSize = 1f / 16f
    private val cellBuckets = Array(gridBucketCount) { ArrayList<Int>(8) }
    private val oversizedIndices = ArrayList<Int>(64)
    private val dynamicIndices = ArrayList<Int>(128)
    private val waterIndices = ArrayList<Int>(32)
    private var querySeenStamp = IntArray(256)
    private var queryStamp = 0
    private val queryResult = ArrayList<Int>(128)

    // Appearance extracted from StarterCharacter / StarterPlayer
    private var headColor = BrickColors.colorFromId(24)
    private var torsoColor = BrickColors.colorFromId(23)
    private var armColor = BrickColors.colorFromId(24)
    private var legColor = BrickColors.colorFromId(119)
    private var shirtTextureUrl = ""
    private var pantsTextureUrl = ""
    private val accessoryHandles = mutableListOf<RbxInstance>()

    init {
        extractAppearance()
        respawnAvatar()
    }

    private fun extractAppearance() {
        val sources = listOfNotNull(place.starterCharacter, place.starterPlayer)
        for (src in sources) {
            for (d in src.getDescendants()) {
                when (d.className) {
                    "Shirt" -> if (shirtTextureUrl.isBlank() && d.textureId.isNotBlank()) shirtTextureUrl = d.textureId
                    "Pants" -> if (pantsTextureUrl.isBlank() && d.textureId.isNotBlank()) pantsTextureUrl = d.textureId
                    "BodyColors" -> {
                        (d.properties["HeadColor3"] as? Color3)?.let { headColor = it }
                        (d.properties["TorsoColor3"] as? Color3)?.let { torsoColor = it }
                        (d.properties["LeftArmColor3"] as? Color3)?.let { armColor = it }
                        (d.properties["LeftLegColor3"] as? Color3)?.let { legColor = it }
                    }
                    "Accessory" -> {
                        d.findFirstChild("Handle")?.takeIf { it.isBasePart }?.let { accessoryHandles.add(it) }
                    }
                }
            }
        }
    }

    fun respawnAvatar() {
        health = maxHealth
        respawnCooldown = 0f
        avatarVel = Vec3.ZERO
        standingPart = null
        lastStandingPartCFrame = null
        seatedPart = null
        isSwimming = false
        platformStand = false
        ragdollPitch = 0f
        ragdollRoll = 0f
        seatExitCooldown = 0f

        val spawn = place.spawnLocations.firstOrNull()
        if (spawn != null) {
            avatarPos = spawn.cframe.position + Vec3(0f, spawn.size.y * 0.5f + 4.2f, 0f)
        } else {
            var bestY = 6f
            for (part in place.allParts) {
                if (!part.canCollide) continue
                val p = part.cframe.position
                if (abs(p.x) < part.size.x * 0.6f && abs(p.z) < part.size.z * 0.6f) {
                    val topY = p.y + part.size.y * 0.5f + 4.2f
                    if (topY > bestY && topY < 200f) bestY = topY
                }
            }
            avatarPos = Vec3(0f, bestY, 0f)
        }
    }

    fun step(
        dt: Float,
        moveInputX: Float,
        moveInputY: Float,
        cameraYawRad: Float,
        jumpRequested: Boolean,
        isFreeCam: Boolean
    ) {
        simTime += dt
        if (toolSwingTimer > 0f) toolSwingTimer = (toolSwingTimer - dt).coerceAtLeast(0f)
        if (seatExitCooldown > 0f) seatExitCooldown = (seatExitCooldown - dt).coerceAtLeast(0f)
        if (respawnCooldown > 0f) {
            respawnCooldown -= dt
            if (respawnCooldown <= 0f) {
                respawnAvatar()
            }
            return
        }

        if (isFreeCam) return

        accumulator = (accumulator + dt).coerceAtMost(0.1f)
        var didJump = jumpRequested

        while (accumulator >= fixedDt) {
            stepFixed(fixedDt, moveInputX, moveInputY, cameraYawRad, didJump)
            didJump = false
            accumulator -= fixedDt
        }
    }

    private fun isWaterVolume(part: RbxInstance): Boolean =
        part.material == com.example.rbx.model.RbxMaterial.Water && !part.canCollide

    private fun hashCell(cx: Int, cy: Int, cz: Int): Int =
        ((cx * 73856093) xor (cy * 19349663) xor (cz * 83492791)) and gridMask

    private fun rebuildSpatialIndex(parts: List<RbxInstance>) {
        for (i in 0 until gridBucketCount) {
            if (cellBuckets[i].isNotEmpty()) cellBuckets[i].clear()
        }
        oversizedIndices.clear()
        dynamicIndices.clear()
        waterIndices.clear()
        if (querySeenStamp.size < parts.size) {
            querySeenStamp = IntArray((parts.size * 3) / 2 + 64)
            queryStamp = 0
        }

        for (idx in parts.indices) {
            val part = parts[idx]
            if (isWaterVolume(part)) {
                waterIndices.add(idx)
            }
            if (!part.canCollide) continue
            if (!part.anchored) {
                dynamicIndices.add(idx)
            }
            val he = worldHalfExtents(part)
            if (he.x > 40f || he.y > 40f || he.z > 40f) {
                oversizedIndices.add(idx)
                continue
            }
            val pos = part.cframe.position
            val minCx = floor((pos.x - he.x) * invCellSize).toInt()
            val maxCx = floor((pos.x + he.x) * invCellSize).toInt()
            val minCy = floor((pos.y - he.y) * invCellSize).toInt()
            val maxCy = floor((pos.y + he.y) * invCellSize).toInt()
            val minCz = floor((pos.z - he.z) * invCellSize).toInt()
            val maxCz = floor((pos.z + he.z) * invCellSize).toInt()

            for (cx in minCx..maxCx) {
                for (cy in minCy..maxCy) {
                    for (cz in minCz..maxCz) {
                        val bucket = cellBuckets[hashCell(cx, cy, cz)]
                        if (bucket.isEmpty() || bucket[bucket.size - 1] != idx) {
                            bucket.add(idx)
                        }
                    }
                }
            }
        }
    }

    private fun queryAabbIndices(center: Vec3, halfExt: Vec3): ArrayList<Int> {
        var stamp = ++queryStamp
        if (stamp == Int.MAX_VALUE) {
            querySeenStamp.fill(0)
            queryStamp = 1
            stamp = 1
        }
        queryResult.clear()

        for (i in oversizedIndices.indices) {
            val idx = oversizedIndices[i]
            querySeenStamp[idx] = stamp
            queryResult.add(idx)
        }

        val minCx = floor((center.x - halfExt.x) * invCellSize).toInt()
        val maxCx = floor((center.x + halfExt.x) * invCellSize).toInt()
        val minCy = floor((center.y - halfExt.y) * invCellSize).toInt()
        val maxCy = floor((center.y + halfExt.y) * invCellSize).toInt()
        val minCz = floor((center.z - halfExt.z) * invCellSize).toInt()
        val maxCz = floor((center.z + halfExt.z) * invCellSize).toInt()

        for (cx in minCx..maxCx) {
            for (cy in minCy..maxCy) {
                for (cz in minCz..maxCz) {
                    val bucket = cellBuckets[hashCell(cx, cy, cz)]
                    for (j in bucket.indices) {
                        val idx = bucket[j]
                        if (querySeenStamp[idx] != stamp) {
                            querySeenStamp[idx] = stamp
                            queryResult.add(idx)
                        }
                    }
                }
            }
        }
        return queryResult
    }

    private fun findOverlappingWater(pos: Vec3, parts: List<RbxInstance>): RbxInstance? {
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

    private fun stepFixed(
        dt: Float,
        moveX: Float,
        moveY: Float,
        cameraYawRad: Float,
        jumpRequested: Boolean
    ) {
        val partsSnapshot = place.allParts.toList()
        val grav = place.gravity.coerceIn(40f, 350f)

        rebuildSpatialIndex(partsSnapshot)

        // 1. Step unanchored dynamic parts + constraints + 3-pass rigid-body contact solver
        for (dynIdx in dynamicIndices) {
            val part = partsSnapshot[dynIdx]
            stepDynamicIntegrate(part, dt, grav, partsSnapshot)
        }
        stepConstraints(dt)
        if (dynamicIndices.isNotEmpty()) {
            repeat(3) { pass ->
                if (pass > 0) rebuildSpatialIndex(partsSnapshot)
                resolveDynamicCollisions(partsSnapshot)
            }
        }
        for (dynIdx in dynamicIndices) {
            val part = partsSnapshot[dynIdx]
            if (part.cframe.position.y < place.fallenPartsDestroyHeight) {
                part.cframe = part.cframe.copy(position = Vec3(0f, 30f, 0f))
                part.velocity = Vec3.ZERO
                part.rotVelocity = Vec3.ZERO
            }
        }

        val activeSeat = seatedPart
        if (activeSeat != null) {
            isSwimming = false
            if (jumpRequested) {
                if (activeSeat.className == "VehicleSeat") {
                    activeSeat.throttleFloat = 0f
                    activeSeat.steerFloat = 0f
                }
                standUp()
                avatarVel = Vec3(0f, jumpPower, 0f)
                isGrounded = false
                onAvatarJump?.invoke()
            } else {
                if (activeSeat.className == "VehicleSeat") {
                    activeSeat.throttleFloat = moveY.coerceIn(-1f, 1f)
                    activeSeat.steerFloat = moveX.coerceIn(-1f, 1f)
                    val oldCf = activeSeat.cframe
                    var nextCf = oldCf
                    if (abs(moveX) > 0.05f) {
                        val revSign = if (moveY < -0.1f) 1f else -1f
                        val turnRate = activeSeat.turnSpeed.coerceIn(0.2f, 10f) * 1.85f
                        nextCf = nextCf * CFrame.fromAnglesXYZ(0f, revSign * moveX * turnRate * dt, 0f)
                    }
                    val driveSpeed = activeSeat.maxSpeed.coerceIn(4f, 200f)
                    val fwd = nextCf.lookVector
                    val horizFwd = Vec3(fwd.x, 0f, fwd.z).let { if (it.lengthSq() > 1e-4f) it.normalized() else Vec3(0f, 0f, -1f) }
                    if (abs(moveY) > 0.05f) {
                        val nextPos = nextCf.position + horizFwd * (moveY * driveSpeed * dt)
                        nextCf = nextCf.copy(position = nextPos)
                        activeSeat.velocity = horizFwd * (moveY * driveSpeed)
                    } else {
                        activeSeat.velocity *= 0.88f
                        if (activeSeat.velocity.lengthSq() > 0.01f) {
                            nextCf = nextCf.copy(position = nextCf.position + activeSeat.velocity * dt)
                        }
                    }
                    activeSeat.cframe = nextCf
                    // Propagate delta transform to directly welded / sibling chassis parts immediately
                    val deltaCf = nextCf * oldCf.inverse()
                    for (c in place.constraints) {
                        if (!c.constraintEnabled) continue
                        if (c.className == "WeldConstraint" || c.className == "Weld") {
                            val other = when {
                                c.part0 === activeSeat -> c.part1
                                c.part1 === activeSeat -> c.part0
                                else -> null
                            }
                            if (other != null && !other.anchored && other !== activeSeat) {
                                val rel = c.weldRelCFrame
                                other.cframe = if (c.part0 === activeSeat && rel != null) {
                                    nextCf * rel
                                } else {
                                    deltaCf * other.cframe
                                }
                                other.velocity = activeSeat.velocity
                            }
                        }
                    }
                }
                avatarPos = activeSeat.cframe.position + Vec3(0f, activeSeat.size.y * 0.5f + 1.85f, 0f)
                val seatLook = activeSeat.cframe.lookVector
                avatarYawRad = atan2(-seatLook.x, -seatLook.z)
                avatarVel = Vec3.ZERO
                isGrounded = true
                walkCycle = 0f
                return
            }
        }

        // Carry avatar with moving platform if standing on one
        val prevPart = standingPart
        val prevCf = lastStandingPartCFrame
        if (isGrounded && prevPart != null && prevCf != null) {
            val delta = prevPart.cframe.position - prevCf.position
            if (delta.lengthSq() < 25f) {
                avatarPos += delta
            }
        }

        // Check if avatar is inside a Water volume
        val waterPart = findOverlappingWater(avatarPos, partsSnapshot)
        isSwimming = waterPart != null

        // Camera-relative horizontal movement vector (disabled during PlatformStand / ragdoll)
        val forward = Vec3(-sin(cameraYawRad), 0f, -cos(cameraYawRad))
        val right = Vec3(cos(cameraYawRad), 0f, -sin(cameraYawRad))
        var desiredDir = if (platformStand) Vec3.ZERO else (right * moveX + forward * moveY)
        if (desiredDir.lengthSq() > 0.01f) {
            moveToTarget = null
        } else if (!platformStand) {
            val targetPos = moveToTarget
            if (targetPos != null) {
                val toTarget = Vec3(targetPos.x - avatarPos.x, 0f, targetPos.z - avatarPos.z)
                if (toTarget.length() <= 1.5f) {
                    moveToTarget = null
                } else {
                    desiredDir = toTarget.normalized()
                }
            }
        }
        val desiredLen = desiredDir.length()
        val moveVec = if (desiredLen > 0.05f) desiredDir / max(1f, desiredLen) else Vec3.ZERO

        val wasGrounded = isGrounded
        if (platformStand) {
            walkCycle = 0f
            val tumbleTarget = if (isGrounded) 1.42f else 0.95f
            ragdollPitch += (tumbleTarget - ragdollPitch) * (dt * 6f).coerceIn(0f, 1f)
            ragdollRoll += (0.28f - ragdollRoll) * (dt * 4f).coerceIn(0f, 1f)
        } else {
            ragdollPitch += (0f - ragdollPitch) * (dt * 12f).coerceIn(0f, 1f)
            ragdollRoll += (0f - ragdollRoll) * (dt * 12f).coerceIn(0f, 1f)
            if (desiredLen > 0.08f) {
                val targetYaw = atan2(-moveVec.x, -moveVec.z)
                avatarYawRad = lerpAngle(avatarYawRad, targetYaw, (dt * 12f).coerceIn(0f, 1f))
                if (isSwimming) {
                    swimCycle += dt * 7.5f * desiredLen.coerceIn(0.5f, 1.3f)
                } else {
                    walkCycle += dt * 11f * desiredLen.coerceIn(0.4f, 1.2f)
                    val stepIdx = (walkCycle / Math.PI.toFloat()).toInt()
                    if (wasGrounded && stepIdx != lastFootstepIndex) {
                        lastFootstepIndex = stepIdx
                        onAvatarStep?.invoke()
                    }
                }
            } else {
                walkCycle = 0f
                lastFootstepIndex = 0
                if (isSwimming) swimCycle += dt * 2.5f
            }
        }

        val effSpeed = if (isSwimming) walkSpeed * 0.78f else walkSpeed
        var vy = if (isSwimming && waterPart != null) {
            val waterTop = waterPart.cframe.position.y + waterPart.size.y * 0.5f
            val submergence = (waterTop - avatarPos.y).coerceIn(-1f, 6f)
            val buoyancyAccel = (submergence * 52f - avatarVel.y * 5.2f)
            var nextVy = avatarVel.y + buoyancyAccel * dt
            if (jumpRequested && !platformStand) {
                nextVy = (jumpPower * 0.62f).coerceAtLeast(24f)
            }
            nextVy.coerceIn(-28f, 36f)
        } else {
            var nextVy = avatarVel.y - grav * dt
            if (jumpRequested && isGrounded && !platformStand) {
                nextVy = jumpPower
                isGrounded = false
                standingPart = null
                onAvatarJump?.invoke()
            }
            nextVy
        }

        avatarVel = if (platformStand) {
            val horizDamp = if (isGrounded) 0.86f else 0.985f
            Vec3(avatarVel.x * horizDamp, vy, avatarVel.z * horizDamp)
        } else {
            Vec3(moveVec.x * effSpeed, vy, moveVec.z * effSpeed)
        }
        avatarPos += avatarVel * dt

        // Resolve collisions against spatially local collidable parts
        val preGround = wasGrounded
        isGrounded = false
        var bestGroundPart: RbxInstance? = null
        val radius = 1.15f
        val halfHeight = 3.0f
        val nearbyIndices = queryAabbIndices(avatarPos, Vec3(3.5f, 4.5f, 3.5f))

        for (nIdx in nearbyIndices.indices) {
            val part = partsSnapshot[nearbyIndices[nIdx]]
            if (!part.canCollide || part.transparency >= 0.99f) continue

            val maxExtent = part.cachedBoundingRadius + 4.5f
            if ((avatarPos - part.cframe.position).lengthSq() > maxExtent * maxExtent) continue

            val feetWorld = avatarPos + Vec3(0f, -halfHeight + radius, 0f)
            val waistWorld = avatarPos
            val headWorld = avatarPos + Vec3(0f, 1.1f, 0f)

            var partTouched = false
            var sidePushVec = Vec3.ZERO

            val feetPush = collideSphereWithPart(feetWorld, radius, part)
            if (feetPush != null) {
                avatarPos += feetPush
                partTouched = true
                if (feetPush.y > 0.001f && avatarVel.y <= 0.5f) {
                    avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                    isGrounded = true
                    bestGroundPart = part
                } else {
                    sidePushVec += feetPush
                }
            }

            for (sample in arrayOf(waistWorld, headWorld)) {
                val push = collideSphereWithPart(sample + (avatarPos - waistWorld), radius * 0.95f, part)
                if (push != null) {
                    avatarPos += push
                    partTouched = true
                    sidePushVec += push
                    if (push.y < -0.01f && avatarVel.y > 0f) {
                        avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                    }
                }
            }

            if (partTouched) {
                if (!part.anchored && sidePushVec.lengthSq() > 1e-5f) {
                    // Push unanchored dynamic rigid body away from avatar
                    val pushDir = Vec3(-sidePushVec.x, 0f, -sidePushVec.z).let {
                        if (it.lengthSq() > 1e-6f) it.normalized() else Vec3(moveVec.x, 0f, moveVec.z)
                    }
                    part.velocity += pushDir * (effSpeed * 0.55f)
                    part.rotVelocity += Vec3(pushDir.z * 0.8f, 0f, -pushDir.x * 0.8f)
                }
                if (part.canTouch) fireTouchIfReady(part)
                if (part.isSeat && seatExitCooldown <= 0f && seatedPart == null && !jumpRequested) {
                    seatedPart = part
                    avatarVel = Vec3.ZERO
                }
            }
        }

        if (!preGround && isGrounded && !isSwimming && avatarVel.y <= -4f) {
            onAvatarLand?.invoke()
        }

        standingPart = bestGroundPart
        lastStandingPartCFrame = bestGroundPart?.cframe

        if (avatarPos.y < place.fallenPartsDestroyHeight.coerceAtLeast(-250f)) {
            onAvatarDied?.invoke()
            respawnAvatar()
        }
    }

    private fun fireTouchIfReady(part: RbxInstance) {
        val last = touchCooldowns[part.id] ?: -10f
        if (simTime - last >= 0.35f) {
            touchCooldowns[part.id] = simTime
            onPartTouched?.invoke(part)
        }
    }

    private fun worldHalfExtents(part: RbxInstance): Vec3 {
        val hx = part.size.x * 0.5f
        val hy = part.size.y * 0.5f
        val hz = part.size.z * 0.5f
        val cf = part.cframe
        return Vec3(
            abs(cf.r00) * hx + abs(cf.r01) * hy + abs(cf.r02) * hz,
            abs(cf.r10) * hx + abs(cf.r11) * hy + abs(cf.r12) * hz,
            abs(cf.r20) * hx + abs(cf.r21) * hy + abs(cf.r22) * hz
        )
    }

    private fun stepDynamicIntegrate(part: RbxInstance, dt: Float, grav: Float, allParts: List<RbxInstance>) {
        val water = findOverlappingWater(part.cframe.position, allParts)
        if (water != null) {
            val waterTop = water.cframe.position.y + water.size.y * 0.5f
            val sub = ((waterTop - (part.cframe.position.y - part.size.y * 0.5f)) / part.size.y.coerceAtLeast(0.5f)).coerceIn(0f, 1.5f)
            val netGravity = grav * (1f - sub * 1.35f) * 0.55f
            part.velocity = (part.velocity + Vec3(0f, -netGravity * dt, 0f)) * 0.94f
            part.rotVelocity *= 0.92f
        } else {
            part.velocity += Vec3(0f, -grav * 0.65f * dt, 0f)
            part.rotVelocity *= 0.97f
        }

        val nextPos = part.cframe.position + part.velocity * dt
        val rotStep = CFrame.fromAnglesXYZ(part.rotVelocity.x * dt, part.rotVelocity.y * dt, part.rotVelocity.z * dt)
        part.cframe = part.cframe.copy(position = nextPos) * rotStep
    }

    private fun resolveDynamicCollisions(allParts: List<RbxInstance>) {
        if (dynamicIndices.isEmpty()) return

        for (d in dynamicIndices.indices) {
            val part = allParts[dynamicIndices[d]]
            if (!part.canCollide) continue
            val halfP = worldHalfExtents(part)
            val massP = (part.size.x * part.size.y * part.size.z * part.density).coerceAtLeast(0.25f)
            val nearby = queryAabbIndices(
                part.cframe.position,
                Vec3(halfP.x + 1f, halfP.y + 1f, halfP.z + 1f)
            )

            for (n in nearby.indices) {
                val other = allParts[nearby[n]]
                if (other === part || !other.canCollide) continue
                val posP = part.cframe.position
                val posO = other.cframe.position

                var normal: Vec3
                var pen: Float

                if (part.shape == PartShape.Ball && other.shape == PartShape.Ball) {
                    val rP = min(part.size.x, min(part.size.y, part.size.z)) * 0.5f
                    val rO = min(other.size.x, min(other.size.y, other.size.z)) * 0.5f
                    val delta = posP - posO
                    val dist = delta.length()
                    pen = (rP + rO) - dist
                    if (pen <= 0f) continue
                    normal = if (dist > 1e-4f) delta / dist else Vec3.UP
                } else if (part.shape == PartShape.Ball) {
                    val rP = min(part.size.x, min(part.size.y, part.size.z)) * 0.5f
                    val push = collideSphereWithPart(posP, rP, other) ?: continue
                    val len = push.length()
                    if (len <= 1e-5f) continue
                    normal = push / len
                    pen = len
                } else {
                    val halfO = worldHalfExtents(other)
                    val delta = posP - posO
                    val ox = (halfP.x + halfO.x) - abs(delta.x)
                    val oy = (halfP.y + halfO.y) - abs(delta.y)
                    val oz = (halfP.z + halfO.z) - abs(delta.z)
                    if (ox <= 0f || oy <= 0f || oz <= 0f) continue

                    normal = when {
                        oy <= ox && oy <= oz -> Vec3(0f, if (delta.y >= 0f) 1f else -1f, 0f)
                        ox <= oz -> Vec3(if (delta.x >= 0f) 1f else -1f, 0f, 0f)
                        else -> Vec3(0f, 0f, if (delta.z >= 0f) 1f else -1f)
                    }
                    pen = min(oy, min(ox, oz))
                }

                val corr = (pen - 0.002f).coerceAtLeast(0f) * 0.85f
                val rest = min(part.restitution, other.restitution).coerceIn(0.05f, 0.85f)
                val fric = ((part.friction + other.friction) * 0.5f).coerceIn(0.05f, 0.95f)
                val damp = (1f - fric * 0.22f).coerceIn(0.35f, 0.98f)

                if (other.anchored) {
                    part.cframe = part.cframe.copy(position = part.cframe.position + normal * corr)
                    val vn = part.velocity.dot(normal)
                    if (vn < 0f) {
                        val bounce = if (abs(vn) > 3.5f) -vn * rest else 0f
                        part.velocity = part.velocity - normal * vn + normal * bounce
                        val tangent = part.velocity - normal * part.velocity.dot(normal)
                        val settledTangent = if (normal.y > 0.5f && tangent.lengthSq() < 0.05f) Vec3.ZERO else tangent * damp
                        part.velocity = normal * part.velocity.dot(normal) + settledTangent
                        if (normal.y > 0.5f && tangent.lengthSq() > 0.4f) {
                            part.rotVelocity = Vec3(tangent.z * 0.25f, part.rotVelocity.y * 0.9f, -tangent.x * 0.25f)
                        } else if (normal.y > 0.5f && part.velocity.lengthSq() < 0.04f) {
                            part.rotVelocity *= 0.65f
                        }
                    }
                } else if (part.id < other.id) {
                    val massO = (other.size.x * other.size.y * other.size.z * other.density).coerceAtLeast(0.25f)
                    val totalMass = massP + massO
                    val ratioP = massO / totalMass
                    val ratioO = massP / totalMass
                    part.cframe = part.cframe.copy(position = part.cframe.position + normal * (corr * ratioP))
                    other.cframe = other.cframe.copy(position = other.cframe.position - normal * (corr * ratioO))

                    val relVel = part.velocity - other.velocity
                    val velAlongNormal = relVel.dot(normal)
                    if (velAlongNormal < 0f) {
                        val effectiveRest = if (abs(velAlongNormal) > 3.5f) rest else 0f
                        val j = -(1f + effectiveRest) * velAlongNormal / (1f / massP + 1f / massO)
                        val impulse = normal * j
                        part.velocity += impulse / massP
                        other.velocity -= impulse / massO
                        // Tangential friction between stacked dynamic bodies
                        val tangent = (part.velocity - other.velocity) - normal * (part.velocity - other.velocity).dot(normal)
                        if (tangent.lengthSq() > 1e-4f) {
                            val jt = tangent * (fric * 0.18f)
                            part.velocity -= jt * ratioP
                            other.velocity += jt * ratioO
                        }
                    }
                }
            }
        }
    }

    private fun resolveConstraintEndpoint(att: RbxInstance?, part: RbxInstance?): Pair<RbxInstance?, Vec3> {
        if (att != null) {
            val host = att.parent?.takeIf { it.isBasePart } ?: part
            return host to att.resolveWorldCFrame().position
        }
        return part to (part?.cframe?.position ?: Vec3.ZERO)
    }

    private fun clampVecByMaxForce(v: Vec3, maxVec: Vec3, dt: Float, mass: Float): Vec3 {
        val factor = (dt / mass.coerceAtLeast(0.25f)).coerceAtLeast(1e-4f)
        return Vec3(
            v.x.coerceIn(-maxVec.x * factor, maxVec.x * factor),
            v.y.coerceIn(-maxVec.y * factor, maxVec.y * factor),
            v.z.coerceIn(-maxVec.z * factor, maxVec.z * factor)
        )
    }

    private fun stepConstraints(dt: Float) {
        if (place.constraints.isEmpty()) return
        for (c in place.constraints.toList()) {
            if (!c.constraintEnabled) continue
            when (c.className) {
                "WeldConstraint", "Weld" -> {
                    val p0 = c.part0 ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    val p1 = c.part1 ?: continue
                    val rel = c.weldRelCFrame ?: run {
                        val computed = if (c.className == "Weld" && (c.c0 != CFrame.IDENTITY || c.c1 != CFrame.IDENTITY)) {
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
                "Motor6D" -> {
                    val p0 = c.part0 ?: continue
                    val p1 = c.part1 ?: continue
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
                    val pivotCf = a0?.resolveWorldCFrame() ?: p0?.cframe ?: continue
                    val targetPart = when {
                        p1 != null && !p1.anchored -> p1
                        p0 != null && !p0.anchored -> p0
                        else -> null
                    } ?: continue
                    if (c.actuatorType.contains("Motor", ignoreCase = true) && abs(c.angularVelocityScalar) > 0.001f) {
                        val axisWorld = pivotCf.rightVector.normalized()
                        val dAngle = c.angularVelocityScalar * dt
                        val rot = CFrame.fromAxisAngle(axisWorld, dAngle)
                        val relPos = targetPart.cframe.position - pivotCf.position
                        val rotatedPos = pivotCf.position + rot.vectorToWorldSpace(relPos)
                        targetPart.cframe = (rot * targetPart.cframe).copy(position = rotatedPos)
                        targetPart.velocity = Vec3.ZERO
                        targetPart.rotVelocity = axisWorld * c.angularVelocityScalar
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
                        val mass1 = (p1.size.x * p1.size.y * p1.size.z * p1.density).coerceAtLeast(1f)
                        p1.velocity -= forceVec * (dt / mass1)
                    }
                    if (!p0.anchored) {
                        val mass0 = (p0.size.x * p0.size.y * p0.size.z * p0.density).coerceAtLeast(1f)
                        p0.velocity += forceVec * (dt / mass0)
                    }
                }
                "LinearVelocity", "BodyVelocity" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = (host.size.x * host.size.y * host.size.z * host.density).coerceAtLeast(0.5f)
                        val alpha = (dt * 10f).coerceIn(0f, 1f)
                        val desiredDelta = (c.moverVelocity - host.velocity) * alpha
                        host.velocity += clampVecByMaxForce(desiredDelta, c.maxForce, dt, mass)
                    }
                }
                "BodyForce" -> {
                    val host = c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = (host.size.x * host.size.y * host.size.z * host.density).coerceAtLeast(0.5f)
                        host.velocity += c.moverForce * (dt / mass)
                    }
                }
                "AlignPosition" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = (host.size.x * host.size.y * host.size.z * host.density).coerceAtLeast(0.5f)
                        val targetPos = c.attachment1?.resolveWorldCFrame()?.position ?: c.moverTargetPos
                        val diff = targetPos - host.cframe.position
                        val desiredDelta = (diff * c.responsiveness.coerceIn(1f, 30f)) - host.velocity
                        host.velocity += clampVecByMaxForce(desiredDelta, c.maxForce, dt, mass)
                    }
                }
                "AlignOrientation" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val targetCf = c.attachment1?.resolveWorldCFrame() ?: c.moverTargetCFrame
                        host.cframe = LuauTweenHelper.lerpCFrame(host.cframe, targetCf.copy(position = host.cframe.position), (dt * c.responsiveness * 0.5f).coerceIn(0f, 1f))
                    }
                }
            }
        }
    }

    private fun collideSphereWithPart(sphereWorld: Vec3, radius: Float, part: RbxInstance): Vec3? {
        val local = part.cframe.pointToObjectSpace(sphereWorld)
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
                if (abs(local.x) > half.x + radius || abs(local.z) > half.z + radius || local.y < -half.y - radius || local.y > half.y + radius) {
                    return null
                }
                val tZ = ((local.z + half.z) / part.size.z.coerceAtLeast(0.01f)).coerceIn(0f, 1f)
                val slopeY = -half.y + tZ * part.size.y
                val clampedX = local.x.coerceIn(-half.x, half.x)
                val clampedZ = local.z.coerceIn(-half.z, half.z)
                val clampedY = local.y.coerceIn(-half.y, slopeY)
                val closest = Vec3(clampedX, clampedY, clampedZ)
                val diff = local - closest
                val distSq = diff.lengthSq()
                if (distSq < radius * radius) {
                    val pushLocal = if (distSq > 1e-6f) {
                        val d = sqrt(distSq)
                        diff * ((radius - d) / d)
                    } else {
                        Vec3(0f, (slopeY + radius) - local.y, 0f)
                    }
                    rotateLocalToWorld(part.cframe, pushLocal)
                } else null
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

    private fun rotateLocalToWorld(cf: CFrame, v: Vec3): Vec3 = Vec3(
        cf.r00 * v.x + cf.r01 * v.y + cf.r02 * v.z,
        cf.r10 * v.x + cf.r11 * v.y + cf.r12 * v.z,
        cf.r20 * v.x + cf.r21 * v.y + cf.r22 * v.z
    )

    private fun lerpAngle(a: Float, b: Float, t: Float): Float {
        var diff = (b - a) % (2f * Math.PI.toFloat())
        if (diff > Math.PI) diff -= (2f * Math.PI.toFloat())
        if (diff < -Math.PI) diff += (2f * Math.PI.toFloat())
        return a + diff * t
    }

    fun buildAvatarLimbs(): List<AvatarLimbRender> {
        val swimPitch = if (isSwimming) -0.45f else 0f
        val rootCf = CFrame.fromTranslation(avatarPos.x, avatarPos.y - (ragdollPitch * 0.85f), avatarPos.z) *
            CFrame.fromAnglesXYZ(0f, avatarYawRad, 0f) *
            CFrame.fromAnglesXYZ(swimPitch + ragdollPitch, 0f, ragdollRoll)

        val (limbs, rightArmTipCf) = if (rigType == AvatarRigType.R15) {
            buildR15Limbs(rootCf)
        } else {
            buildR6Limbs(rootCf)
        }

        val hasExtra = accessoryHandles.isNotEmpty() || equippedTool != null
        if (!hasExtra) return limbs

        val all = limbs.toMutableList()
        val headCf = rootCf * CFrame.fromTranslation(0f, if (rigType == AvatarRigType.R15) 1.72f else 1.55f, 0f)
        for (handle in accessoryHandles) {
            all.add(
                AvatarLimbRender(
                    cframe = headCf * CFrame.fromTranslation(0f, 0.55f, 0f),
                    size = handle.size,
                    color = handle.color,
                    shape = handle.shape,
                    textureId = handle.resolveEffectiveTextureId(),
                    meshKey = handle.resolveEffectiveMeshKey()
                )
            )
        }

        val tool = equippedTool
        val toolHandle = tool?.findFirstChild("Handle")?.takeIf { it.isBasePart }
        if (tool != null && toolHandle != null) {
            val toolCf = rightArmTipCf *
                CFrame.fromTranslation(-tool.gripPos.x, -tool.gripPos.y - 0.1f, -0.75f - tool.gripPos.z) *
                CFrame.fromAnglesXYZ(-0.35f, 0f, 0f)
            toolHandle.cframe = toolCf
            all.add(
                AvatarLimbRender(
                    cframe = toolCf,
                    size = toolHandle.size,
                    color = toolHandle.color,
                    shape = toolHandle.shape,
                    textureId = toolHandle.resolveEffectiveTextureId(),
                    meshKey = toolHandle.resolveEffectiveMeshKey()
                )
            )
        }
        return all
    }

    private fun computeRightArmToolAngle(baseSwing: Float): Float {
        if (equippedTool == null && toolSwingTimer <= 0f) return baseSwing
        val swingAlpha = if (toolSwingTimer > 0f) sin((toolSwingTimer / 0.28f) * Math.PI.toFloat()) else 0f
        return 1.25f - swingAlpha * 1.35f
    }

    private fun poseFor(vararg names: String): CFrame {
        if (avatarPoseOverrides.isEmpty()) return CFrame.IDENTITY
        for (n in names) {
            avatarPoseOverrides[n]?.let { return it }
        }
        return CFrame.IDENTITY
    }

    private fun buildR6Limbs(rootCf: CFrame): Pair<List<AvatarLimbRender>, CFrame> {
        val swing = when {
            isSeated -> 0f
            isSwimming -> sin(swimCycle) * 0.95f
            !isGrounded -> 0.55f
            else -> sin(walkCycle) * 0.55f
        }
        val torsoCf = rootCf * poseFor("Torso", "HumanoidRootPart")
        val headCf = torsoCf * CFrame.fromTranslation(0f, 1.55f, 0f) * poseFor("Head", "Neck")

        fun pivotedLimb(offsetX: Float, pivotY: Float, limbCenterOffsetY: Float, angleX: Float, pose: CFrame): Pair<CFrame, CFrame> {
            val joint = torsoCf *
                CFrame.fromTranslation(offsetX, pivotY, 0f) *
                CFrame.fromAnglesXYZ(angleX, 0f, 0f) *
                pose
            return (joint * CFrame.fromTranslation(0f, limbCenterOffsetY, 0f)) to joint
        }

        val rightAngle = computeRightArmToolAngle(if (isSwimming) 1.35f + swing * 0.5f else swing)
        val leftAngle = if (isSwimming) 1.35f - swing * 0.5f else -swing
        val (leftArmCf, _) = pivotedLimb(-1.5f, 0.85f, -0.85f, leftAngle, poseFor("Left Arm", "LeftArm", "Left Shoulder"))
        val (rightArmCf, rightJoint) = pivotedLimb(1.5f, 0.85f, -0.85f, rightAngle, poseFor("Right Arm", "RightArm", "Right Shoulder"))
        val rightHandCf = rightJoint * CFrame.fromTranslation(0f, -1.75f, 0f)
        val legAngle = if (isSeated) 1.42f else if (isSwimming) sin(swimCycle * 1.4f) * 0.45f else swing
        val otherLegAngle = if (isSeated) 1.42f else if (isSwimming) -sin(swimCycle * 1.4f) * 0.45f else -swing
        val (leftLegCf, _) = pivotedLimb(-0.5f, -1.0f, -1.0f, legAngle, poseFor("Left Leg", "LeftLeg", "Left Hip"))
        val (rightLegCf, _) = pivotedLimb(0.5f, -1.0f, -1.0f, otherLegAngle, poseFor("Right Leg", "RightLeg", "Right Hip"))

        return listOf(
            AvatarLimbRender(headCf, Vec3(1.25f, 1.15f, 1.25f), headColor, PartShape.Block, isHead = true),
            AvatarLimbRender(torsoCf, Vec3(2.0f, 2.0f, 1.0f), torsoColor, textureId = shirtTextureUrl),
            AvatarLimbRender(leftArmCf, Vec3(0.95f, 2.0f, 0.95f), armColor, textureId = shirtTextureUrl),
            AvatarLimbRender(rightArmCf, Vec3(0.95f, 2.0f, 0.95f), armColor, textureId = shirtTextureUrl),
            AvatarLimbRender(leftLegCf, Vec3(0.95f, 2.0f, 0.95f), legColor, textureId = pantsTextureUrl),
            AvatarLimbRender(rightLegCf, Vec3(0.95f, 2.0f, 0.95f), legColor, textureId = pantsTextureUrl)
        ) to rightHandCf
    }

    private fun buildR15Limbs(rootCf: CFrame): Pair<List<AvatarLimbRender>, CFrame> {
        val isMoving = !isSeated && (walkCycle > 0.01f || isSwimming)
        val swing = when {
            isSeated -> 0f
            isSwimming -> sin(swimCycle) * 0.95f
            !isGrounded -> 0.62f
            else -> sin(walkCycle) * 0.65f
        }
        val bobY = if (isGrounded && !isSwimming && isMoving) abs(sin(walkCycle)) * 0.14f else 0f
        val torsoTwist = if (isGrounded && isMoving) sin(walkCycle) * 0.08f else 0f

        val lowerTorsoCf = rootCf *
            CFrame.fromTranslation(0f, -0.62f + bobY, 0f) *
            CFrame.fromAnglesXYZ(0f, torsoTwist * 0.4f, 0f) *
            poseFor("LowerTorso", "Root")
        val upperTorsoCf = lowerTorsoCf *
            CFrame.fromTranslation(0f, 0.96f, 0f) *
            CFrame.fromAnglesXYZ(if (isMoving && isGrounded) -0.06f else 0f, torsoTwist, 0f) *
            poseFor("UpperTorso", "Torso", "Waist")
        val headCf = upperTorsoCf * CFrame.fromTranslation(0f, 1.28f, 0f) * poseFor("Head", "Neck")

        var rightHandWorld = upperTorsoCf
        fun buildArm(sideX: Float, shoulderAngle: Float, upperName: String, lowerName: String, handName: String, r6Alias: String): List<AvatarLimbRender> {
            val elbowBend = if (!isGrounded || isSwimming) -0.55f else (-0.18f - max(0f, shoulderAngle) * 0.4f)
            val upperJoint = upperTorsoCf *
                CFrame.fromTranslation(sideX, 0.52f, 0f) *
                CFrame.fromAnglesXYZ(shoulderAngle, 0f, if (sideX < 0f) -0.06f else 0.06f) *
                poseFor(upperName, r6Alias)
            val upperCf = upperJoint * CFrame.fromTranslation(0f, -0.42f, 0f)
            val lowerJoint = upperJoint *
                CFrame.fromTranslation(0f, -0.84f, 0f) *
                CFrame.fromAnglesXYZ(elbowBend, 0f, 0f) *
                poseFor(lowerName)
            val lowerCf = lowerJoint * CFrame.fromTranslation(0f, -0.36f, 0f)
            val handCf = lowerJoint * CFrame.fromTranslation(0f, -0.84f, 0f) * poseFor(handName)
            if (sideX > 0f) rightHandWorld = handCf
            return listOf(
                AvatarLimbRender(upperCf, Vec3(0.88f, 0.86f, 0.88f), armColor, textureId = shirtTextureUrl),
                AvatarLimbRender(lowerCf, Vec3(0.84f, 0.74f, 0.84f), armColor, textureId = shirtTextureUrl),
                AvatarLimbRender(handCf, Vec3(0.82f, 0.34f, 0.82f), armColor)
            )
        }

        fun buildLeg(sideX: Float, hipAngle: Float, upperName: String, lowerName: String, footName: String, r6Alias: String): List<AvatarLimbRender> {
            val kneeBend = if (isSeated) -1.25f else if (!isGrounded && !isSwimming) 0.55f else max(0f, -hipAngle) * 0.72f + 0.06f
            val hipJoint = lowerTorsoCf *
                CFrame.fromTranslation(sideX, -0.36f, 0f) *
                CFrame.fromAnglesXYZ(hipAngle, 0f, 0f) *
                poseFor(upperName, r6Alias)
            val upperCf = hipJoint * CFrame.fromTranslation(0f, -0.45f, 0f)
            val kneeJoint = hipJoint *
                CFrame.fromTranslation(0f, -0.90f, 0f) *
                CFrame.fromAnglesXYZ(kneeBend, 0f, 0f) *
                poseFor(lowerName)
            val lowerCf = kneeJoint * CFrame.fromTranslation(0f, -0.42f, 0f)
            val footCf = kneeJoint * CFrame.fromTranslation(0f, -0.92f, 0f) * poseFor(footName)
            return listOf(
                AvatarLimbRender(upperCf, Vec3(0.92f, 0.92f, 0.92f), legColor, textureId = pantsTextureUrl),
                AvatarLimbRender(lowerCf, Vec3(0.88f, 0.86f, 0.88f), legColor, textureId = pantsTextureUrl),
                AvatarLimbRender(footCf, Vec3(0.88f, 0.28f, 0.94f), legColor)
            )
        }

        val rightArmAngle = computeRightArmToolAngle(if (isSwimming) 1.35f + swing * 0.5f else swing)
        val leftArmAngle = if (isSwimming) 1.35f - swing * 0.5f else -swing
        val list = ArrayList<AvatarLimbRender>(15)
        list.add(AvatarLimbRender(headCf, Vec3(1.22f, 1.16f, 1.22f), headColor, PartShape.Block, isHead = true))
        list.add(AvatarLimbRender(upperTorsoCf, Vec3(1.96f, 1.32f, 1.02f), torsoColor, textureId = shirtTextureUrl))
        list.add(AvatarLimbRender(lowerTorsoCf, Vec3(1.92f, 0.66f, 0.98f), torsoColor, textureId = pantsTextureUrl))
        list.addAll(buildArm(-1.46f, leftArmAngle, "LeftUpperArm", "LeftLowerArm", "LeftHand", "Left Arm"))
        list.addAll(buildArm(1.46f, rightArmAngle, "RightUpperArm", "RightLowerArm", "RightHand", "Right Arm"))
        list.addAll(buildLeg(-0.50f, if (isSeated) 1.35f else if (isSwimming) sin(swimCycle * 1.4f) * 0.4f else swing, "LeftUpperLeg", "LeftLowerLeg", "LeftFoot", "Left Leg"))
        list.addAll(buildLeg(0.50f, if (isSeated) 1.35f else if (isSwimming) -sin(swimCycle * 1.4f) * 0.4f else -swing, "RightUpperLeg", "RightLowerLeg", "RightFoot", "Right Leg"))
        return list to rightHandWorld
    }
}
