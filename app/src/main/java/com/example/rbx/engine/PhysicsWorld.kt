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

    fun applyAvatarImpulse(impulse: Vec3) {
        avatarVel += impulse
    }
    var avatarYawRad: Float = 0f
    var isGrounded: Boolean = false
        private set
    var rigType: AvatarRigType = place.avatarRigType
        set(value) {
            if (field == value) return
            field = value
            val rig = localCharacterRig
            if (rig != null && rig.rigType != value) {
                val cb = onRigRebuildRequested
                if (cb != null) {
                    cb(value)
                } else {
                    attachLocalCharacterRig(
                        CharacterRigBuilder.buildOrCloneRig(
                            place = place,
                            rigType = value,
                            playerName = rig.model.name,
                            rootCf = currentRootCFrame()
                        )
                    )
                }
            }
        }

    var localCharacterRig: CharacterRigHandle? = null
        private set
    var onRigRebuildRequested: ((AvatarRigType) -> Unit)? = null

    fun attachLocalCharacterRig(rig: CharacterRigHandle) {
        localCharacterRig = rig
        rigType = rig.rigType
        hipHeight = rig.humanoid.humanoidHipHeight
        walkSpeed = rig.humanoid.humanoidWalkSpeed.let { if (it > 0f) it else walkSpeed }
        jumpPower = rig.humanoid.humanoidJumpPower.let { if (it > 0f) it else jumpPower }
        jumpHeight = rig.humanoid.humanoidJumpHeight
        autoRotate = rig.humanoid.humanoidAutoRotate
        lastPartCount = -1
        syncRigFromPhysics(dt = 0f)
    }

    fun ensureLocalRig(): CharacterRigHandle {
        localCharacterRig?.let { return it }
        val built = CharacterRigBuilder.buildOrCloneRig(
            place = place,
            rigType = rigType,
            playerName = "Builder",
            rootCf = currentRootCFrame()
        )
        localCharacterRig = built
        return built
    }

    var health: Float = 100f
        set(value) {
            val prev = field
            field = value.coerceIn(0f, maxHealth)
            localCharacterRig?.humanoid?.humanoidHealth = field
            if (field <= 0f && prev > 0f && respawnCooldown <= 0f) {
                respawnCooldown = 1.6f
                updateHumanoidStateTracking()
                onAvatarDied?.invoke()
            }
        }
    var maxHealth: Float = 100f
        set(value) {
            field = value.coerceAtLeast(1f)
            localCharacterRig?.humanoid?.humanoidMaxHealth = field
        }
    var walkSpeed: Float = 18f
        set(value) {
            field = value
            localCharacterRig?.humanoid?.humanoidWalkSpeed = value
        }
    var jumpPower: Float = 52f
        set(value) {
            field = value
            localCharacterRig?.humanoid?.humanoidJumpPower = value
        }
    var jumpHeight: Float = 7.2f
        set(value) {
            field = value
            localCharacterRig?.humanoid?.humanoidJumpHeight = value
        }
    var hipHeight: Float = if (place.avatarRigType == AvatarRigType.R15) 2.0f else 0f
        set(value) {
            field = value
            localCharacterRig?.humanoid?.humanoidHipHeight = value
        }
    var autoRotate: Boolean = true
        set(value) {
            field = value
            localCharacterRig?.humanoid?.humanoidAutoRotate = value
        }
    var moveDirection: Vec3 = Vec3.ZERO
        private set
    var respawnCooldown: Float = 0f
        private set

    var walkCycle: Float = 0f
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
    var isClimbing: Boolean = false
        private set
    var platformStand: Boolean = false
        set(value) {
            field = value
            localCharacterRig?.humanoid?.humanoidPlatformStand = value
        }
    var avatarPoseOverrides: Map<String, CFrame> = emptyMap()
    var avatarCollisionGroup: String = "Default"
    private var ragdollPitch: Float = 0f
    private var ragdollRoll: Float = 0f
    private var fallingDownTimer: Float = 0f
    private var gettingUpTimer: Float = 0f
    private var forcedState: String? = null
    private var seatExitCooldown: Float = 0f
    private var swimCycle: Float = 0f
    private var moveToTarget: Vec3? = null
    private var moveToPart: RbxInstance? = null
    private var moveToActive: Boolean = false
    private var moveToElapsed: Float = 0f
    private var lastReportedHumanoidState: String = "Idle"
    private var lastRunningSpeed: Float = -1f
    private var wasJumpingState: Boolean = false
    private var wasFreeFallState: Boolean = false
    private var lastSeatedReported: RbxInstance? = null
    private val noCollisionPairs = HashSet<String>()
    private val solverManifolds = ArrayList<PhysicsContactManifold>(128)
    private val ikPoseScratch = HashMap<String, CFrame>()
    private val proceduralPoseScratch = HashMap<String, CFrame>(16)
    private var wasProceduralActive: Boolean = false

    fun moveTo(target: Vec3, part: RbxInstance? = null) {
        moveToPart = part
        moveToTarget = if (part != null) part.cframe.pointToObjectSpace(target) else target
        moveToActive = true
        moveToElapsed = 0f
        localCharacterRig?.humanoid?.let { h ->
            h.humanoidWalkToPoint = target
            h.humanoidWalkToPart = part
        }
    }

    fun triggerToolSwing() {
        toolSwingTimer = 0.28f
    }

    fun standUp() {
        if (seatedPart != null) {
            seatedPart = null
            seatExitCooldown = 0.9f
            avatarPos += Vec3(0f, 1.4f, 0f)
            localCharacterRig?.humanoid?.let { h ->
                h.humanoidSit = false
                h.humanoidSeatPart = null
            }
            updateHumanoidStateTracking()
        }
    }

    fun teleportAvatarTo(targetPos: Vec3) {
        avatarPos = targetPos
        avatarVel = Vec3.ZERO
        seatedPart = null
        standingPart = null
        lastStandingPartCFrame = null
        seatExitCooldown = 0f
        isClimbing = false
        fallingDownTimer = 0f
        gettingUpTimer = 0f
        forcedState = null
        syncRigFromPhysics(dt = 0f)
    }

    fun changeHumanoidState(stateName: String) {
        when (stateName.lowercase()) {
            "ragdoll", "fallingdown" -> {
                fallingDownTimer = 1.8f
                gettingUpTimer = 0f
                forcedState = if (stateName.equals("Ragdoll", ignoreCase = true)) "Ragdoll" else "FallingDown"
            }
            "gettingup" -> {
                fallingDownTimer = 0f
                gettingUpTimer = 0.45f
                forcedState = "GettingUp"
            }
            "platformstanding" -> {
                platformStand = true
                forcedState = null
            }
            "running", "landed", "idle" -> {
                platformStand = false
                fallingDownTimer = 0f
                gettingUpTimer = 0f
                forcedState = null
            }
            "jumping" -> if (isGrounded || isClimbing || isSwimming) {
                isClimbing = false
                avatarVel = Vec3(avatarVel.x, jumpPower, avatarVel.z)
                isGrounded = false
                onAvatarJump?.invoke()
            }
        }
        updateHumanoidStateTracking()
    }

    fun getHumanoidState(): String = when {
        health <= 0f || respawnCooldown > 0f -> "Dead"
        platformStand -> "PlatformStanding"
        fallingDownTimer > 0f -> forcedState ?: "FallingDown"
        gettingUpTimer > 0f -> "GettingUp"
        isSeated -> "Seated"
        isClimbing -> "Climbing"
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
    var onHumanoidStateChanged: ((oldState: String, newState: String) -> Unit)? = null
    var onHumanoidRunning: ((speed: Float) -> Unit)? = null
    var onHumanoidJumping: ((active: Boolean) -> Unit)? = null
    var onHumanoidFreeFalling: ((active: Boolean) -> Unit)? = null
    var onHumanoidSeated: ((active: Boolean, seat: RbxInstance?) -> Unit)? = null
    var onHumanoidClimbing: ((speed: Float) -> Unit)? = null
    var onHumanoidSwimming: ((speed: Float) -> Unit)? = null
    var onMoveToFinished: ((reached: Boolean) -> Unit)? = null

    private var accumulator: Float = 0f
    private val fixedDt: Float = 1f / 60f

    // 16-stud uniform spatial hash for dynamic bodies; static parts use shared place.spatialIndex BVH
    private val gridBucketCount = 2048
    private val gridMask = gridBucketCount - 1
    private val invCellSize = 1f / 16f
    private val dynamicCellBuckets = Array(gridBucketCount) { ArrayList<Int>(2) }
    private val dynamicOversizedIndices = ArrayList<Int>(16)
    private val dynamicIndices = ArrayList<Int>(128)
    private val waterIndices = ArrayList<Int>(32)
    private var querySeenStamp = IntArray(256)
    private var queryStamp = 0
    private val queryPartsResult = ArrayList<RbxInstance>(128)
    private val halfExtScratch = FloatArray(3)
    private val constraintsScratch = ArrayList<RbxInstance>(64)
    private var cachedPartsSnapshot: List<RbxInstance> = emptyList()
    private var lastStaticRevision = -1
    private var lastPartCount = -1

    init {
        respawnAvatar()
        ensureSpatialIndexUpToDate()
    }

    fun respawnAvatar() {
        health = maxHealth
        respawnCooldown = 0f
        avatarVel = Vec3.ZERO
        standingPart = null
        lastStandingPartCFrame = null
        seatedPart = null
        isSwimming = false
        isClimbing = false
        platformStand = false
        ragdollPitch = 0f
        ragdollRoll = 0f
        fallingDownTimer = 0f
        gettingUpTimer = 0f
        forcedState = null
        seatExitCooldown = 0f
        val wasMovingTo = moveToActive
        moveDirection = Vec3.ZERO
        moveToActive = false
        moveToTarget = null
        moveToPart = null
        if (wasMovingTo) onMoveToFinished?.invoke(false)
        localCharacterRig?.humanoid?.let { h ->
            h.humanoidHealth = health
            h.humanoidSit = false
            h.humanoidSeatPart = null
            h.humanoidMoveDirection = Vec3.ZERO
        }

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
        if (localCharacterRig != null) {
            syncRigFromPhysics(dt = 0f)
        }
        updateHumanoidStateTracking()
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
        syncRigFromPhysics(dt)
    }

    private fun isTerrainVoxelProxy(part: RbxInstance): Boolean =
        part.name == "TerrainVoxel" && part.parent?.className == "Terrain" && place.terrainVoxelEngine.hasVoxels

    private fun isWaterVolume(part: RbxInstance): Boolean =
        part.material == com.example.rbx.model.RbxMaterial.Water && !part.canCollide && !isTerrainVoxelProxy(part)

    private fun hashCell(cx: Int, cy: Int, cz: Int): Int =
        ((cx * 73856093) xor (cy * 19349663) xor (cz * 83492791)) and gridMask

    private fun insertPartIntoGrid(
        idx: Int,
        part: RbxInstance,
        buckets: Array<ArrayList<Int>>,
        oversized: ArrayList<Int>
    ) {
        worldHalfExtentsInto(part, halfExtScratch)
        val hex = halfExtScratch[0]
        val hey = halfExtScratch[1]
        val hez = halfExtScratch[2]
        if (hex > 40f || hey > 40f || hez > 40f) {
            oversized.add(idx)
            return
        }
        val pos = part.cframe.position
        val minCx = floor((pos.x - hex) * invCellSize).toInt()
        val maxCx = floor((pos.x + hex) * invCellSize).toInt()
        val minCy = floor((pos.y - hey) * invCellSize).toInt()
        val maxCy = floor((pos.y + hey) * invCellSize).toInt()
        val minCz = floor((pos.z - hez) * invCellSize).toInt()
        val maxCz = floor((pos.z + hez) * invCellSize).toInt()

        for (cx in minCx..maxCx) {
            for (cy in minCy..maxCy) {
                for (cz in minCz..maxCz) {
                    val bucket = buckets[hashCell(cx, cy, cz)]
                    if (bucket.isEmpty() || bucket[bucket.size - 1] != idx) {
                        bucket.add(idx)
                    }
                }
            }
        }
    }

    private fun ensureSpatialIndexUpToDate(): List<RbxInstance> {
        place.spatialIndex.ensureUpToDate(place)
        val rev = place.staticPhysicsRevision
        val count = place.allParts.size
        if (rev != lastStaticRevision || count != lastPartCount) {
            val parts = place.allParts.toList()
            cachedPartsSnapshot = parts
            lastStaticRevision = rev
            lastPartCount = count

            dynamicIndices.clear()
            waterIndices.clear()
            if (querySeenStamp.size < parts.size) {
                querySeenStamp = IntArray((parts.size * 3) / 2 + 64)
                queryStamp = 0
            }

            val rigPartIds = localCharacterRig?.rigPartIds
            for (idx in parts.indices) {
                val part = parts[idx]
                if (rigPartIds != null && part.id in rigPartIds) continue
                if (isTerrainVoxelProxy(part)) continue
                if (isWaterVolume(part)) {
                    waterIndices.add(idx)
                }
                if (part.canCollide && !part.anchored) {
                    dynamicIndices.add(idx)
                }
            }
        }

        val parts = cachedPartsSnapshot
        for (i in 0 until gridBucketCount) {
            if (dynamicCellBuckets[i].isNotEmpty()) dynamicCellBuckets[i].clear()
        }
        dynamicOversizedIndices.clear()
        if (dynamicIndices.isNotEmpty()) {
            for (i in dynamicIndices.indices) {
                val idx = dynamicIndices[i]
                val part = parts[idx]
                if (part.canCollide) {
                    insertPartIntoGrid(idx, part, dynamicCellBuckets, dynamicOversizedIndices)
                }
            }
        }
        return parts
    }

    internal fun queryAabbParts(
        cx: Float,
        cy: Float,
        cz: Float,
        hx: Float,
        hy: Float,
        hz: Float
    ): ArrayList<RbxInstance> {
        queryPartsResult.clear()
        place.spatialIndex.queryStaticAabb(
            cx - hx, cy - hy, cz - hz,
            cx + hx, cy + hy, cz + hz,
            queryPartsResult
        )

        val parts = cachedPartsSnapshot
        if (dynamicIndices.isNotEmpty()) {
            var stamp = ++queryStamp
            if (stamp == Int.MAX_VALUE) {
                querySeenStamp.fill(0)
                queryStamp = 1
                stamp = 1
            }
            for (i in dynamicOversizedIndices.indices) {
                val idx = dynamicOversizedIndices[i]
                querySeenStamp[idx] = stamp
                queryPartsResult.add(parts[idx])
            }

            val minCx = floor((cx - hx) * invCellSize).toInt()
            val maxCx = floor((cx + hx) * invCellSize).toInt()
            val minCy = floor((cy - hy) * invCellSize).toInt()
            val maxCy = floor((cy + hy) * invCellSize).toInt()
            val minCz = floor((cz - hz) * invCellSize).toInt()
            val maxCz = floor((cz + hz) * invCellSize).toInt()

            for (gx in minCx..maxCx) {
                for (gy in minCy..maxCy) {
                    for (gz in minCz..maxCz) {
                        val dBucket = dynamicCellBuckets[hashCell(gx, gy, gz)]
                        for (j in dBucket.indices) {
                            val idx = dBucket[j]
                            if (querySeenStamp[idx] != stamp) {
                                querySeenStamp[idx] = stamp
                                queryPartsResult.add(parts[idx])
                            }
                        }
                    }
                }
            }
        }
        return queryPartsResult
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
        val grav = place.gravity.coerceIn(40f, 350f)
        val partsSnapshot = ensureSpatialIndexUpToDate()

        // Rebuild NoCollisionConstraint pair filter and step dynamic bodies + constraints + 8-iteration PGS solver
        refreshNoCollisionPairs()
        for (dynIdx in dynamicIndices) {
            val part = partsSnapshot[dynIdx]
            stepDynamicIntegrate(part, dt, grav, partsSnapshot)
        }
        stepConstraints(dt)
        stepNpcRigs(dt)
        if (dynamicIndices.isNotEmpty()) {
            solveDynamicCollisionsPgs(partsSnapshot)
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
            moveDirection = Vec3.ZERO
            localCharacterRig?.humanoid?.humanoidMoveDirection = Vec3.ZERO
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
                    for (i in place.constraints.indices) {
                        val c = place.constraints[i]
                        if (!c.constraintEnabled) continue
                        if (isWeldLikeClass(c.className)) {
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

        // Check if avatar is inside a Water volume or smooth voxel Water
        val waterPart = findOverlappingWater(avatarPos, partsSnapshot)
        val inTerrainWater = place.terrainVoxelEngine.hasVoxels &&
            (place.terrainVoxelEngine.sampleMaterialAt(avatarPos) == com.example.rbx.model.RbxMaterial.Water ||
                place.terrainVoxelEngine.sampleMaterialAt(avatarPos - Vec3(0f, 1.2f, 0f)) == com.example.rbx.model.RbxMaterial.Water)
        isSwimming = waterPart != null || inTerrainWater

        // Camera-relative horizontal movement vector (disabled during PlatformStand / ragdoll)
        val forward = Vec3(-sin(cameraYawRad), 0f, -cos(cameraYawRad))
        val right = Vec3(cos(cameraYawRad), 0f, -sin(cameraYawRad))
        var desiredDir = if (platformStand) Vec3.ZERO else (right * moveX + forward * moveY)
        if (desiredDir.lengthSq() > 0.01f) {
            if (moveToActive) {
                moveToActive = false
                moveToTarget = null
                moveToPart = null
                onMoveToFinished?.invoke(false)
            }
        } else if (!platformStand && moveToActive) {
            val targetPos = moveToPart?.let { p ->
                val localOffset = moveToTarget ?: Vec3.ZERO
                p.cframe.pointToWorldSpace(localOffset)
            } ?: moveToTarget
            if (targetPos != null) {
                moveToElapsed += dt
                val toTarget = Vec3(targetPos.x - avatarPos.x, 0f, targetPos.z - avatarPos.z)
                if (toTarget.length() <= 1.5f) {
                    moveToActive = false
                    moveToTarget = null
                    moveToPart = null
                    onMoveToFinished?.invoke(true)
                } else if (moveToElapsed >= 8.0f) {
                    moveToActive = false
                    moveToTarget = null
                    moveToPart = null
                    onMoveToFinished?.invoke(false)
                } else {
                    desiredDir = toTarget.normalized()
                }
            }
        }
        val desiredLen = desiredDir.length()
        val moveVec = if (desiredLen > 0.05f) desiredDir / max(1f, desiredLen) else Vec3.ZERO
        moveDirection = moveVec
        localCharacterRig?.humanoid?.humanoidMoveDirection = moveVec

        if (fallingDownTimer > 0f) {
            fallingDownTimer = (fallingDownTimer - dt).coerceAtLeast(0f)
            if (fallingDownTimer <= 0f) gettingUpTimer = 0.45f
        } else if (gettingUpTimer > 0f) {
            gettingUpTimer = (gettingUpTimer - dt).coerceAtLeast(0f)
            if (gettingUpTimer <= 0f) forcedState = null
        }
        val inRagdoll = platformStand || fallingDownTimer > 0f

        // Detect climbable TrussPart or ladder-tagged surfaces near avatar torso
        val nearbyClimb = queryAabbParts(avatarPos.x, avatarPos.y, avatarPos.z, 2.2f, 3.0f, 2.2f)
        var climbPart: RbxInstance? = null
        val rigPartIds = localCharacterRig?.rigPartIds
        for (nIdx in nearbyClimb.indices) {
            val p = nearbyClimb[nIdx]
            if (!p.canCollide || isTerrainVoxelProxy(p)) continue
            if (rigPartIds != null && p.id in rigPartIds) continue
            if (p.className == "TrussPart" || "Ladder" in p.partTags || "Climbable" in p.partTags) {
                val lp = p.cframe.pointToObjectSpace(avatarPos)
                val h = p.size * 0.5f
                if (abs(lp.x) <= h.x + 1.55f && abs(lp.z) <= h.z + 1.55f && lp.y >= -h.y - 2.5f && lp.y <= h.y + 1.2f) {
                    climbPart = p
                    break
                }
            }
        }
        isClimbing = !inRagdoll && !isSwimming && !isSeated && climbPart != null &&
            (!isGrounded || abs(moveY) > 0.1f)

        val wasGrounded = isGrounded
        if (inRagdoll) {
            walkCycle = 0f
            val tumbleTarget = if (isGrounded) 1.42f else 0.95f
            ragdollPitch += (tumbleTarget - ragdollPitch) * (dt * 6f).coerceIn(0f, 1f)
            ragdollRoll += (0.28f - ragdollRoll) * (dt * 4f).coerceIn(0f, 1f)
        } else {
            ragdollPitch += (0f - ragdollPitch) * (dt * 12f).coerceIn(0f, 1f)
            ragdollRoll += (0f - ragdollRoll) * (dt * 12f).coerceIn(0f, 1f)
            if (desiredLen > 0.08f) {
                if (autoRotate) {
                    val targetYaw = atan2(-moveVec.x, -moveVec.z)
                    avatarYawRad = lerpAngle(avatarYawRad, targetYaw, (dt * 12f).coerceIn(0f, 1f))
                }
                if (isSwimming || isClimbing) {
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

        val effSpeed = when {
            isClimbing -> walkSpeed * 0.72f
            isSwimming -> walkSpeed * 0.78f
            gettingUpTimer > 0f -> walkSpeed * 0.35f
            else -> walkSpeed
        }
        var vy = when {
            isClimbing -> {
                if (jumpRequested) {
                    isClimbing = false
                    onAvatarJump?.invoke()
                    jumpPower * 0.9f
                } else {
                    (moveY * walkSpeed * 0.75f).coerceIn(-walkSpeed * 0.6f, walkSpeed * 0.8f)
                }
            }
            isSwimming -> {
                val waterTop = waterPart?.let { it.cframe.position.y + it.size.y * 0.5f }
                    ?: run {
                        var top = avatarPos.y + 0.5f
                        for (step in 0..4) {
                            val probeY = avatarPos.y + step * 2f
                            if (place.terrainVoxelEngine.sampleMaterialAt(Vec3(avatarPos.x, probeY, avatarPos.z)) == com.example.rbx.model.RbxMaterial.Water) {
                                top = probeY + 2f
                            }
                        }
                        top
                    }
                val submergence = (waterTop - avatarPos.y).coerceIn(-1f, 6f)
                val buoyancyAccel = (submergence * 52f - avatarVel.y * 5.2f)
                var nextVy = avatarVel.y + buoyancyAccel * dt
                if (jumpRequested && !inRagdoll) {
                    nextVy = (jumpPower * 0.62f).coerceAtLeast(24f)
                }
                nextVy.coerceIn(-28f, 36f)
            }
            else -> {
                var nextVy = avatarVel.y - grav * dt
                if (jumpRequested && isGrounded && !inRagdoll) {
                    nextVy = jumpPower
                    isGrounded = false
                    standingPart = null
                    onAvatarJump?.invoke()
                }
                nextVy
            }
        }

        avatarVel = if (inRagdoll) {
            val horizDamp = if (isGrounded) 0.86f else 0.985f
            Vec3(avatarVel.x * horizDamp, vy, avatarVel.z * horizDamp)
        } else if (isClimbing) {
            Vec3(moveVec.x * effSpeed * 0.45f, vy, moveVec.z * effSpeed * 0.45f)
        } else {
            Vec3(moveVec.x * effSpeed, vy, moveVec.z * effSpeed)
        }
        avatarPos += avatarVel * dt

        // Resolve collisions against smooth voxel terrain & spatially local collidable parts
        val preGround = wasGrounded
        isGrounded = false
        var bestGroundPart: RbxInstance? = null
        val rigScale = (localCharacterRig?.currentScale ?: 1f).coerceAtLeast(0.1f)
        val radius = 1.15f * rigScale
        val halfHeight = if (rigType == AvatarRigType.R15) {
            (hipHeight + 1.0f * rigScale).coerceIn(1.2f, 16f)
        } else {
            (hipHeight + 3.0f * rigScale).coerceIn(1.2f, 16f)
        }

        val terrainInst = place.workspace.findFirstChildOfClass("Terrain")
        val terrainCollidable = place.terrainVoxelEngine.hasVoxels &&
            (terrainInst == null || (terrainInst.canCollide && place.areCollisionGroupsCollidable(avatarCollisionGroup, terrainInst.collisionGroup)))
        if (terrainCollidable) {
            val feetWorld = avatarPos + Vec3(0f, -halfHeight + radius, 0f)
            place.terrainVoxelEngine.collideSphere(feetWorld, radius)?.let { push ->
                avatarPos += push
                if (push.y > 0.001f && avatarVel.y <= 0.5f) {
                    avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                    isGrounded = true
                }
            }
            for (sIdx in 0..1) {
                val yOff = if (sIdx == 0) 0f else 1.1f * rigScale
                place.terrainVoxelEngine.collideSphere(Vec3(avatarPos.x, avatarPos.y + yOff, avatarPos.z), radius * 0.95f)?.let { push ->
                    avatarPos += push
                    if (push.y < -0.01f && avatarVel.y > 0f) {
                        avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                    }
                }
            }
        }

        val nearbyParts = queryAabbParts(
            avatarPos.x, avatarPos.y, avatarPos.z,
            3.5f * rigScale, halfHeight + 1.5f, 3.5f * rigScale
        )

        for (nIdx in nearbyParts.indices) {
            val part = nearbyParts[nIdx]
            if (rigPartIds != null && part.id in rigPartIds) continue
            if (!part.canCollide || part.transparency >= 0.99f || isTerrainVoxelProxy(part)) continue
            if (!place.areCollisionGroupsCollidable(avatarCollisionGroup, part.collisionGroup)) continue

            val maxExtent = part.cachedBoundingRadius + halfHeight + 1.5f
            if ((avatarPos - part.cframe.position).lengthSq() > maxExtent * maxExtent) continue

            val feetWorld = avatarPos + Vec3(0f, -halfHeight + radius, 0f)
            var partTouched = false
            var sidePushVec = Vec3.ZERO
            var contactWorldApprox = feetWorld

            val feetPush = collideSphereWithPart(feetWorld, radius, part)
            if (feetPush != null) {
                avatarPos += feetPush
                partTouched = true
                contactWorldApprox = feetWorld - feetPush.normalized() * radius
                if (feetPush.y > 0.001f && avatarVel.y <= 0.5f) {
                    avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                    isGrounded = true
                    bestGroundPart = part
                } else {
                    sidePushVec += feetPush
                }
            }

            for (sIdx in 0..1) {
                val yOff = if (sIdx == 0) 0f else 1.1f * rigScale
                val samplePos = Vec3(avatarPos.x, avatarPos.y + yOff, avatarPos.z)
                val push = collideSphereWithPart(samplePos, radius * 0.95f, part)
                if (push != null) {
                    avatarPos += push
                    partTouched = true
                    sidePushVec += push
                    contactWorldApprox = samplePos - push.normalized() * radius
                    if (push.y < -0.01f && avatarVel.y > 0f) {
                        avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                    }
                }
            }

            if (partTouched) {
                if (!part.anchored && sidePushVec.lengthSq() > 1e-5f) {
                    // Apply off-center linear + angular impulse to unanchored dynamic rigid body
                    val pushDir = Vec3(-sidePushVec.x, 0f, -sidePushVec.z).let {
                        if (it.lengthSq() > 1e-6f) it.normalized() else Vec3(moveVec.x, 0f, moveVec.z)
                    }
                    val imp = pushDir * (effSpeed * 0.55f)
                    part.velocity += imp
                    val lever = contactWorldApprox - part.cframe.position
                    val massP = partMass(part)
                    part.rotVelocity += applyWorldAngularImpulse(part, lever.cross(imp * massP), massP)
                }
                if (part.canTouch) fireTouchIfReady(part)
                if (part.isSeat && seatExitCooldown <= 0f && seatedPart == null && !jumpRequested) {
                    seatedPart = part
                    avatarVel = Vec3.ZERO
                    localCharacterRig?.humanoid?.let { h ->
                        h.humanoidSit = true
                        h.humanoidSeatPart = part
                    }
                }
            }
        }

        if (!preGround && isGrounded && !isSwimming && avatarVel.y <= -4f) {
            if (avatarVel.y < -82f && fallingDownTimer <= 0f) {
                fallingDownTimer = 1.4f
                forcedState = "FallingDown"
            }
            onAvatarLand?.invoke()
        }

        standingPart = bestGroundPart
        lastStandingPartCFrame = bestGroundPart?.cframe

        updateHumanoidStateTracking()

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

    private fun isWeldLikeClass(className: String): Boolean =
        className == "WeldConstraint" || className == "Weld" || className == "ManualWeld" ||
            className == "Glue" || className == "Snap"

    private fun worldHalfExtentsInto(part: RbxInstance, out: FloatArray) {
        val hx = part.size.x * 0.5f
        val hy = part.size.y * 0.5f
        val hz = part.size.z * 0.5f
        val cf = part.cframe
        out[0] = abs(cf.r00) * hx + abs(cf.r01) * hy + abs(cf.r02) * hz
        out[1] = abs(cf.r10) * hx + abs(cf.r11) * hy + abs(cf.r12) * hz
        out[2] = abs(cf.r20) * hx + abs(cf.r21) * hy + abs(cf.r22) * hz
    }

    private fun partMass(part: RbxInstance): Float =
        (part.size.x * part.size.y * part.size.z * part.density).coerceIn(0.25f, 1_000_000f)

    private fun localPrincipalInertia(part: RbxInstance, mass: Float): Vec3 {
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

    private fun applyWorldAngularImpulse(
        part: RbxInstance,
        worldAngularImpulse: Vec3,
        mass: Float = partMass(part)
    ): Vec3 {
        val iDiag = localPrincipalInertia(part, mass)
        val localImp = part.cframe.vectorToObjectSpace(worldAngularImpulse)
        val localDw = Vec3(localImp.x / iDiag.x, localImp.y / iDiag.y, localImp.z / iDiag.z)
        return part.cframe.vectorToWorldSpace(localDw)
    }

    private fun angularEffectiveTerm(part: RbxInstance, r: Vec3, dir: Vec3, mass: Float): Float {
        val rxn = r.cross(dir)
        return applyWorldAngularImpulse(part, rxn, mass).cross(r).dot(dir)
    }

    private fun stepDynamicIntegrate(part: RbxInstance, dt: Float, grav: Float, allParts: List<RbxInstance>) {
        val water = findOverlappingWater(part.cframe.position, allParts)
        val inTerrainWater = water == null && place.terrainVoxelEngine.hasVoxels &&
            place.terrainVoxelEngine.sampleMaterialAt(part.cframe.position) == com.example.rbx.model.RbxMaterial.Water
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

        // Clamp runaway angular speed while preserving smooth 3D tumbling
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

    private fun resolveDynamicVsTerrain(part: RbxInstance, massP: Float) {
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

        // Test inscribed sphere + 8 OBB corners so angled blocks generate off-center tipping torque on terrain slopes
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

    private fun resolveSingleBodyContactImpulse(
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

    private fun noCollisionPairKey(a: RbxInstance, b: RbxInstance): String =
        if (a.id <= b.id) "${a.id}\u0000${b.id}" else "${b.id}\u0000${a.id}"

    private fun refreshNoCollisionPairs() {
        noCollisionPairs.clear()
        for (c in place.constraints) {
            if (!c.constraintEnabled) continue
            when (c.className) {
                "NoCollisionConstraint" -> {
                    val p0 = c.part0 ?: continue
                    val p1 = c.part1 ?: continue
                    noCollisionPairs.add(noCollisionPairKey(p0, p1))
                }
                "WeldConstraint", "Weld", "ManualWeld", "Glue", "Snap", "Motor6D", "Rotate" -> {
                    val p0 = c.part0 ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    val p1 = c.part1 ?: continue
                    noCollisionPairs.add(noCollisionPairKey(p0, p1))
                }
            }
        }
    }

    private fun isNoCollisionPair(a: RbxInstance, b: RbxInstance): Boolean =
        noCollisionPairs.isNotEmpty() && noCollisionPairKey(a, b) in noCollisionPairs

    private fun solveDynamicCollisionsPgs(allParts: List<RbxInstance>) {
        if (dynamicIndices.isEmpty()) return
        solverManifolds.clear()

        for (d in dynamicIndices.indices) {
            val part = allParts[dynamicIndices[d]]
            if (!part.canCollide) continue
            val massP = partMass(part)

            resolveDynamicVsTerrain(part, massP)

            worldHalfExtentsInto(part, halfExtScratch)
            val pPos = part.cframe.position
            val nearby = queryAabbParts(
                pPos.x, pPos.y, pPos.z,
                halfExtScratch[0] + 1f, halfExtScratch[1] + 1f, halfExtScratch[2] + 1f
            )
            val rigPartIds = localCharacterRig?.rigPartIds

            for (n in nearby.indices) {
                val other = nearby[n]
                if (other === part || !other.canCollide || isTerrainVoxelProxy(other)) continue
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

    private fun stepConstraints(dt: Float) {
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
                    if (abs(c.desiredAngle - c.currentAngle) > 1e-4f && c.motorTransform == CFrame.IDENTITY) {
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
                            val m0 = partMass(p0); val m1 = partMass(p1)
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
                        // Lock orientation on Prismatic rail while allowing position shift along axis
                        val a1LocalRot = a1?.cframe ?: CFrame.IDENTITY
                        val targetRot = (a0Cf * a1LocalRot.inverse()).copy(position = freePart.cframe.position)
                        freePart.cframe = targetRot
                        freePart.rotVelocity = anchorPart.rotVelocity
                    } else if (c.actuatorType.contains("Motor", ignoreCase = true) && abs(c.angularVelocityScalar) > 0.001f) {
                        val spin = CFrame.fromAxisAngle(axis, c.angularVelocityScalar * dt)
                        freePart.cframe = (spin * freePart.cframe).copy(position = freePart.cframe.position).orthonormalize()
                        freePart.rotVelocity = axis * c.angularVelocityScalar
                    }

                    // Snap attachment point back onto slide line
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

                    // Linear actuator along rail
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
                        val mass1 = partMass(p1).coerceAtLeast(1f)
                        p1.velocity -= forceVec * (dt / mass1)
                    }
                    if (!p0.anchored) {
                        val mass0 = partMass(p0).coerceAtLeast(1f)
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
                        val m0 = partMass(p0); val m1 = partMass(p1); val tot = m0 + m1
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
                    if (!p1.anchored) p1.rotVelocity += applyWorldAngularImpulse(p1, torqueV)
                    if (!p0.anchored) p0.rotVelocity -= applyWorldAngularImpulse(p0, torqueV)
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
                    // Keep gimbal cross axes orthogonal via soft angular alignment around twist axis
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
                        val m0 = partMass(p0).coerceAtLeast(0.5f)
                        p0.velocity += fVec * (dt / m0)
                    }
                    if (!p1.anchored) {
                        val m1 = partMass(p1).coerceAtLeast(0.5f)
                        p1.velocity -= fVec * (dt / m1)
                    }
                }
                "LinearVelocity", "BodyVelocity" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = partMass(host).coerceAtLeast(0.5f)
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
                        val mass = partMass(host).coerceAtLeast(0.5f)
                        host.velocity += c.moverForce * (dt / mass)
                    }
                }
                "VectorForce" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = partMass(host).coerceAtLeast(0.5f)
                        val localF = if (c.forceVec.lengthSq() > 1e-6f) c.forceVec else c.moverForce
                        val worldForce = resolveRelativeFrame(c, host).vectorToWorldSpace(localF)
                        host.velocity += worldForce * (dt / mass)
                        if (!c.applyAtCenterOfMass && c.attachment0 != null) {
                            val r = c.attachment0!!.resolveWorldCFrame().position - host.cframe.position
                            host.rotVelocity += applyWorldAngularImpulse(host, r.cross(worldForce) * dt, mass)
                        }
                    }
                }
                "Torque" -> {
                    val host = c.attachment0?.parent?.takeIf { it.isBasePart } ?: c.parent?.takeIf { it.isBasePart } ?: continue
                    if (!host.anchored) {
                        val mass = partMass(host).coerceAtLeast(0.5f)
                        val worldTorque = resolveRelativeFrame(c, host).vectorToWorldSpace(c.torqueVec)
                        host.rotVelocity += applyWorldAngularImpulse(host, worldTorque * dt, mass)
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
                        val mass = partMass(host).coerceAtLeast(0.5f)
                        val diff = targetW - host.rotVelocity
                        val diffLen = diff.length()
                        if (diffLen > 1e-4f) {
                            val iDiag = localPrincipalInertia(host, mass)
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
                            val m0 = partMass(p0); val m1 = partMass(p1)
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
                            val mass = partMass(p0).coerceAtLeast(0.5f)
                            val diff = targetPos - pos0
                            val desiredDelta = (diff * c.responsiveness.coerceIn(1f, 30f)) - p0.velocity
                            p0.velocity += clampVecByMaxForce(desiredDelta, c.maxForce, dt, mass)
                        }
                    } else if (p1 != null && !p1.anchored) {
                        val mass = partMass(p1).coerceAtLeast(0.5f)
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
                        val mt = c.maxForce // MaxTorque vector stored in maxForce for BodyGyro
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
                        val mass = partMass(host).coerceAtLeast(0.5f)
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
                        val mass = partMass(host).coerceAtLeast(0.5f)
                        val mt = c.maxForce // MaxTorque vector stored in maxForce
                        val targetW = c.angularVelocityVec
                        val alpha = (dt * (c.springStiffness / 125f).coerceIn(2f, 30f)).coerceIn(0f, 1f)
                        val iDiag = localPrincipalInertia(host, mass)
                        val avgI = ((iDiag.x + iDiag.y + iDiag.z) / 3f).coerceAtLeast(0.05f)
                        val diff = (targetW - host.rotVelocity) * alpha
                        host.rotVelocity += clampVecByMaxForce(diff, mt, dt, avgI)
                    }
                }
            }
        }
    }

    private fun collideSphereWithPart(sphereWorld: Vec3, radius: Float, part: RbxInstance): Vec3? {
        val local = part.cframe.pointToObjectSpace(sphereWorld)
        if (part.className == "UnionOperation" || part.className == "IntersectOperation") {
            val hulls = part.resolvePhysicsHulls()
            if (hulls.isNotEmpty()) {
                val pushLocal = com.example.rbx.parser.DracoAndCsgDecoder.collideSphereWithHullsLocal(local, radius, hulls)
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

    private fun currentRootCFrame(): CFrame {
        val swimPitch = if (isSwimming) -0.45f else 0f
        return CFrame.fromTranslation(avatarPos.x, avatarPos.y - (ragdollPitch * 0.85f), avatarPos.z) *
            CFrame.fromAnglesXYZ(0f, avatarYawRad, 0f) *
            CFrame.fromAnglesXYZ(swimPitch + ragdollPitch, 0f, ragdollRoll)
    }

    private fun updateHumanoidStateTracking() {
        val newState = getHumanoidState()
        val oldState = lastReportedHumanoidState
        if (newState != oldState) {
            lastReportedHumanoidState = newState
            onHumanoidStateChanged?.invoke(oldState, newState)
        }
        val jumpingNow = newState == "Jumping"
        if (jumpingNow != wasJumpingState) {
            wasJumpingState = jumpingNow
            onHumanoidJumping?.invoke(jumpingNow)
        }
        val freeFallNow = newState == "Freefall"
        if (freeFallNow != wasFreeFallState) {
            wasFreeFallState = freeFallNow
            onHumanoidFreeFalling?.invoke(freeFallNow)
        }
        if (seatedPart !== lastSeatedReported) {
            lastSeatedReported = seatedPart
            onHumanoidSeated?.invoke(seatedPart != null, seatedPart)
        }
        val horizSpeed = sqrt(avatarVel.x * avatarVel.x + avatarVel.z * avatarVel.z)
        if (isGrounded && !isSeated && !isClimbing && !isSwimming) {
            if (abs(horizSpeed - lastRunningSpeed) > 0.25f) {
                lastRunningSpeed = horizSpeed
                onHumanoidRunning?.invoke(horizSpeed)
            }
        } else if (lastRunningSpeed > 0f) {
            lastRunningSpeed = 0f
            onHumanoidRunning?.invoke(0f)
        }
        if (isClimbing) {
            onHumanoidClimbing?.invoke(abs(avatarVel.y))
        }
        if (isSwimming) {
            onHumanoidSwimming?.invoke(avatarVel.length())
        }
    }

    private fun stepNpcRigs(dt: Float) {
        val localModel = localCharacterRig?.model
        for (child in place.workspace.children) {
            if (child.className == "Model" && child !== localModel) {
                if (child.findFirstChildOfClass("Humanoid") != null) {
                    CharacterRigBuilder.solveNpcModelMotors(child, dt)
                }
            }
        }
    }

    fun syncRigFromPhysics(dt: Float = 0f) {
        val rig = ensureLocalRig()
        ikPoseScratch.clear()
        val rootCf = currentRootCFrame()
        PhysicsPgsAndIk.solveIkControls(place.constraints, rootCf, ikPoseScratch)
        buildProceduralPoses(rig.rigType)
        CharacterRigBuilder.solveRigMotorHierarchy(
            rig = rig,
            rootCf = rootCf,
            dt = dt,
            autoStepDesiredAngles = true,
            proceduralPoses = proceduralPoseScratch,
            animationOverrides = avatarPoseOverrides,
            ikOverrides = ikPoseScratch,
            equippedTool = equippedTool
        )
        rig.rootPart.velocity = avatarVel
    }

    fun buildAvatarLimbs(): List<AvatarLimbRender> {
        val rig = ensureLocalRig()
        syncRigFromPhysics(dt = 0f)

        val result = ArrayList<AvatarLimbRender>(20)
        for (part in rig.model.getDescendants()) {
            if (!part.isBasePart) continue
            if (part === rig.rootPart || part.name == "HumanoidRootPart") continue
            if (part.transparency >= 0.99f) continue

            val parentAcc = part.parent?.takeIf { it.className == "Accessory" || it.className == "Hat" }
            val wrap = if (parentAcc != null) {
                part.findFirstChildOfClass("WrapLayer") ?: parentAcc.findFirstChildOfClass("WrapLayer")
            } else null
            val puff = wrap?.wrapPuffiness ?: 1f

            val isHeadPart = part.name == "Head"
            val customFaceTex = if (isHeadPart) {
                part.findFirstChild("face")?.takeIf { it.className == "Decal" }?.textureId?.takeIf { it.isNotBlank() } ?: ""
            } else ""
            val texId = if (isHeadPart) customFaceTex else part.resolveEffectiveTextureId()
            val showProceduralSmile = isHeadPart && customFaceTex.isBlank()

            result.add(
                AvatarLimbRender(
                    cframe = part.cframe,
                    size = part.size * puff,
                    color = part.color,
                    shape = part.shape,
                    isHead = showProceduralSmile,
                    textureId = texId,
                    meshKey = part.resolveEffectiveMeshKey()
                )
            )
        }

        val tool = equippedTool
        val toolHandle = tool?.findFirstChild("Handle")?.takeIf { it.isBasePart }
        if (tool != null && toolHandle != null && toolHandle.parent?.isDescendantOf(rig.model) != true) {
            result.add(
                AvatarLimbRender(
                    cframe = toolHandle.cframe,
                    size = toolHandle.size,
                    color = toolHandle.color,
                    shape = toolHandle.shape,
                    textureId = toolHandle.resolveEffectiveTextureId(),
                    meshKey = toolHandle.resolveEffectiveMeshKey()
                )
            )
        }
        return result
    }

    private fun computeRightArmToolAngle(baseSwing: Float): Float {
        if (equippedTool == null && toolSwingTimer <= 0f) return baseSwing
        val swingAlpha = if (toolSwingTimer > 0f) sin((toolSwingTimer / 0.28f) * Math.PI.toFloat()) else 0f
        return 1.25f - swingAlpha * 1.35f
    }

    private fun buildProceduralPoses(activeRig: AvatarRigType) {
        proceduralPoseScratch.clear()
        val isMoving = !isSeated && (walkCycle > 0.01f || isSwimming)
        val hasProceduralActivity = isMoving || !isGrounded || isSeated || isSwimming ||
            equippedTool != null || toolSwingTimer > 0f
        if (!hasProceduralActivity) {
            if (wasProceduralActive) {
                wasProceduralActive = false
                if (activeRig == AvatarRigType.R6) {
                    proceduralPoseScratch["Left Arm"] = CFrame.IDENTITY
                    proceduralPoseScratch["Right Arm"] = CFrame.IDENTITY
                    proceduralPoseScratch["Left Leg"] = CFrame.IDENTITY
                    proceduralPoseScratch["Right Leg"] = CFrame.IDENTITY
                } else {
                    proceduralPoseScratch["LowerTorso"] = CFrame.IDENTITY
                    proceduralPoseScratch["UpperTorso"] = CFrame.IDENTITY
                    proceduralPoseScratch["LeftUpperArm"] = CFrame.IDENTITY
                    proceduralPoseScratch["LeftLowerArm"] = CFrame.IDENTITY
                    proceduralPoseScratch["RightUpperArm"] = CFrame.IDENTITY
                    proceduralPoseScratch["RightLowerArm"] = CFrame.IDENTITY
                    proceduralPoseScratch["LeftUpperLeg"] = CFrame.IDENTITY
                    proceduralPoseScratch["LeftLowerLeg"] = CFrame.IDENTITY
                    proceduralPoseScratch["RightUpperLeg"] = CFrame.IDENTITY
                    proceduralPoseScratch["RightLowerLeg"] = CFrame.IDENTITY
                }
            }
            return
        }
        wasProceduralActive = true
        val swing = when {
            isSeated -> 0f
            isSwimming -> sin(swimCycle) * 0.95f
            !isGrounded -> if (activeRig == AvatarRigType.R15) 0.62f else 0.55f
            else -> sin(walkCycle) * if (activeRig == AvatarRigType.R15) 0.65f else 0.55f
        }
        val rightArmAngle = computeRightArmToolAngle(if (isSwimming) 1.35f + swing * 0.5f else swing)
        val leftArmAngle = if (isSwimming) 1.35f - swing * 0.5f else -swing
        val leftLegAngle = if (isSeated) 1.42f else if (isSwimming) sin(swimCycle * 1.4f) * 0.45f else swing
        val rightLegAngle = if (isSeated) 1.42f else if (isSwimming) -sin(swimCycle * 1.4f) * 0.45f else -swing

        if (activeRig == AvatarRigType.R6) {
            proceduralPoseScratch["Left Arm"] = CFrame.fromAnglesXYZ(leftArmAngle, 0f, 0f)
            proceduralPoseScratch["Right Arm"] = CFrame.fromAnglesXYZ(rightArmAngle, 0f, 0f)
            proceduralPoseScratch["Left Leg"] = CFrame.fromAnglesXYZ(leftLegAngle, 0f, 0f)
            proceduralPoseScratch["Right Leg"] = CFrame.fromAnglesXYZ(rightLegAngle, 0f, 0f)
        } else {
            val bobY = if (isGrounded && !isSwimming && isMoving) abs(sin(walkCycle)) * 0.14f else 0f
            val torsoTwist = if (isGrounded && isMoving) sin(walkCycle) * 0.08f else 0f
            proceduralPoseScratch["LowerTorso"] = CFrame.fromTranslation(0f, bobY, 0f) * CFrame.fromAnglesXYZ(0f, torsoTwist * 0.4f, 0f)
            proceduralPoseScratch["UpperTorso"] = CFrame.fromAnglesXYZ(if (isMoving && isGrounded) -0.06f else 0f, torsoTwist, 0f)

            val lElbow = if (!isGrounded || isSwimming) -0.55f else (-0.18f - max(0f, leftArmAngle) * 0.4f)
            val rElbow = if (!isGrounded || isSwimming) -0.55f else (-0.18f - max(0f, rightArmAngle) * 0.4f)
            proceduralPoseScratch["LeftUpperArm"] = CFrame.fromAnglesXYZ(leftArmAngle, 0f, -0.06f)
            proceduralPoseScratch["LeftLowerArm"] = CFrame.fromAnglesXYZ(lElbow, 0f, 0f)
            proceduralPoseScratch["RightUpperArm"] = CFrame.fromAnglesXYZ(rightArmAngle, 0f, 0.06f)
            proceduralPoseScratch["RightLowerArm"] = CFrame.fromAnglesXYZ(rElbow, 0f, 0f)

            val lKnee = if (isSeated) -1.25f else if (!isGrounded && !isSwimming) 0.55f else max(0f, -leftLegAngle) * 0.72f + 0.06f
            val rKnee = if (isSeated) -1.25f else if (!isGrounded && !isSwimming) 0.55f else max(0f, -rightLegAngle) * 0.72f + 0.06f
            proceduralPoseScratch["LeftUpperLeg"] = CFrame.fromAnglesXYZ(leftLegAngle, 0f, 0f)
            proceduralPoseScratch["LeftLowerLeg"] = CFrame.fromAnglesXYZ(lKnee, 0f, 0f)
            proceduralPoseScratch["RightUpperLeg"] = CFrame.fromAnglesXYZ(rightLegAngle, 0f, 0f)
            proceduralPoseScratch["RightLowerLeg"] = CFrame.fromAnglesXYZ(rKnee, 0f, 0f)
        }
    }
}
