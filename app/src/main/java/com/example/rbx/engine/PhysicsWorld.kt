package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fixed-timestep Roblox physics & R6/R15 Humanoid controller.
 */
class PhysicsWorld(
    private val place: RbxPlace,
    private val contentResolver: RbxContentResolver? = null
) {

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
    @Volatile var rigType: AvatarRigType = place.avatarRigType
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
                            rootCf = currentRootCFrame(),
                            contentResolver = contentResolver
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
            rootCf = currentRootCFrame(),
            contentResolver = contentResolver
        )
        localCharacterRig = built
        return built
    }

    @Volatile var health: Float = 100f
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
    @Volatile var maxHealth: Float = 100f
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
    @Volatile var seatedPart: RbxInstance? = null
        private set
    val isSeated: Boolean get() = seatedPart != null
    @Volatile var isSwimming: Boolean = false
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
        PhysicsDynamicsSolver.isTerrainVoxelProxy(part, place)

    private fun isWaterVolume(part: RbxInstance): Boolean =
        PhysicsDynamicsSolver.isWaterVolume(part, place)

    private fun hashCell(cx: Int, cy: Int, cz: Int): Int =
        ((cx * 73856093) xor (cy * 19349663) xor (cz * 83492791)) and gridMask

    private fun insertPartIntoGrid(
        idx: Int,
        part: RbxInstance,
        buckets: Array<ArrayList<Int>>,
        oversized: ArrayList<Int>
    ) {
        PhysicsDynamicsSolver.worldHalfExtentsInto(part, halfExtScratch)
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

    private fun findOverlappingWater(pos: Vec3, parts: List<RbxInstance>): RbxInstance? =
        PhysicsDynamicsSolver.findOverlappingWater(pos, parts, waterIndices)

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
        PhysicsConstraintSolver.refreshNoCollisionPairs(place.constraints, noCollisionPairs)
        for (dynIdx in dynamicIndices) {
            val part = partsSnapshot[dynIdx]
            PhysicsDynamicsSolver.stepDynamicIntegrate(place, part, dt, grav, partsSnapshot, waterIndices)
        }
        PhysicsConstraintSolver.stepConstraints(dt, place, constraintsScratch)
        stepNpcRigs(dt)
        if (dynamicIndices.isNotEmpty()) {
            PhysicsDynamicsSolver.solveDynamicCollisionsPgs(
                place = place,
                allParts = partsSnapshot,
                dynamicIndices = dynamicIndices,
                rigPartIds = localCharacterRig?.rigPartIds,
                halfExtScratch = halfExtScratch,
                solverManifolds = solverManifolds,
                queryAabbParts = ::queryAabbParts,
                isNoCollisionPair = { a, b -> PhysicsConstraintSolver.isNoCollisionPair(a, b, noCollisionPairs) }
            )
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
                        if (PhysicsConstraintSolver.isWeldLikeClass(c.className)) {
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
        if (isGrounded && prevPart != null && prevCf != null && prevPart.cframe != prevCf) {
            if (prevPart.anchored) {
                place.spatialIndex.notifyStaticPartMoved(prevPart)
            }
            val relLocal = prevCf.pointToObjectSpace(avatarPos)
            val carriedPos = prevPart.cframe.pointToWorldSpace(relLocal)
            val delta = carriedPos - avatarPos
            if (delta.lengthSq() < 25f) {
                avatarPos = carriedPos
                val prevFwd = prevCf.lookVector
                val curFwd = prevPart.cframe.lookVector
                val prevYaw = atan2(-prevFwd.x, -prevFwd.z)
                val curYaw = atan2(-curFwd.x, -curFwd.z)
                var dYaw = curYaw - prevYaw
                if (dYaw > Math.PI) dYaw -= (2f * Math.PI.toFloat())
                if (dYaw < -Math.PI) dYaw += (2f * Math.PI.toFloat())
                if (abs(dYaw) < 0.5f) avatarYawRad += dYaw
            }
        }

        // Check if avatar is inside a Water volume or smooth voxel Water
        val waterPart = findOverlappingWater(avatarPos, partsSnapshot)
        val inTerrainWater = place.terrainVoxelEngine.hasVoxels &&
            (place.terrainVoxelEngine.sampleMaterialAt(avatarPos) == RbxMaterial.Water ||
                place.terrainVoxelEngine.sampleMaterialAt(avatarPos - Vec3(0f, 1.0f, 0f)) == RbxMaterial.Water ||
                (avatarVel.y <= 14f && place.terrainVoxelEngine.sampleMaterialAt(avatarPos - Vec3(0f, 1.8f, 0f)) == RbxMaterial.Water))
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
            if (p.className == "TrussPart" || p.hasTag("Ladder") || p.hasTag("Climbable")) {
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
                        val vs = TerrainVoxelEngine.VOXEL_SIZE
                        val gx = floor(avatarPos.x / vs).toInt()
                        val gz = floor(avatarPos.z / vs).toInt()
                        val startGy = floor((avatarPos.y - 2f) / vs).toInt()
                        var topY = avatarPos.y
                        for (dy in 0..8) {
                            val gy = startGy + dy
                            if (place.terrainVoxelEngine.getMaterial(gx, gy, gz) == RbxMaterial.Water) {
                                val occ = place.terrainVoxelEngine.getOccupancy(gx, gy, gz).coerceIn(0.5f, 1f)
                                topY = (gy + occ) * vs
                            } else if (dy > 1) {
                                break
                            }
                        }
                        topY
                    }
                val targetFloatY = waterTop - 0.5f
                val submergence = (targetFloatY - avatarPos.y).coerceIn(-2f, 6f)
                val buoyancyAccel = (submergence * 40f - avatarVel.y * 7.2f)
                var nextVy = (avatarVel.y + buoyancyAccel * dt).coerceIn(-24f, 22f)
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

        val maxStepHeight = 2.1f * rigScale
        var steppedUpThisTick = false

        for (nIdx in nearbyParts.indices) {
            val part = nearbyParts[nIdx]
            if (rigPartIds != null && part.id in rigPartIds) continue
            if (!part.canCollide || part.transparency >= 0.99f || isTerrainVoxelProxy(part)) continue
            if (!place.areCollisionGroupsCollidable(avatarCollisionGroup, part.collisionGroup)) continue

            val maxExtent = part.cachedBoundingRadius + halfHeight + 1.5f
            if ((avatarPos - part.cframe.position).lengthSq() > maxExtent * maxExtent) continue

            val posBeforePart = avatarPos
            val feetWorld = avatarPos + Vec3(0f, -halfHeight + radius, 0f)
            var partTouched = false
            var sidePushVec = Vec3.ZERO
            var contactWorldApprox = feetWorld
            var groundedByThisPart = false

            val feetPush = PhysicsDynamicsSolver.collideSphereWithPart(feetWorld, radius, part)
            if (feetPush != null) {
                avatarPos += feetPush
                partTouched = true
                contactWorldApprox = feetWorld - feetPush.normalized() * radius
                val horizPush = sqrt(feetPush.x * feetPush.x + feetPush.z * feetPush.z)
                if (feetPush.y > 0.001f && avatarVel.y <= 0.5f && feetPush.y >= horizPush * 0.45f) {
                    avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                    isGrounded = true
                    bestGroundPart = part
                    groundedByThisPart = true
                } else {
                    sidePushVec += feetPush
                }
            }

            for (sIdx in 0..1) {
                val yOff = if (sIdx == 0) 0f else 1.1f * rigScale
                val samplePos = Vec3(avatarPos.x, avatarPos.y + yOff, avatarPos.z)
                val push = PhysicsDynamicsSolver.collideSphereWithPart(samplePos, radius * 0.95f, part)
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

            // Stair / low-ledge step-up when walking horizontally into a step <= maxStepHeight
            if (!steppedUpThisTick &&
                !groundedByThisPart &&
                (preGround || isGrounded) &&
                !isClimbing && !isSwimming && !inRagdoll &&
                part.shape != com.example.rbx.model.PartShape.Wedge &&
                moveVec.lengthSq() > 0.01f &&
                (sidePushVec.x * moveVec.x + sidePushVec.z * moveVec.z) < -1e-4f
            ) {
                val pCf = part.cframe
                val pHalf = part.size * 0.5f
                val pHalfExtY = abs(pCf.r10) * pHalf.x + abs(pCf.r11) * pHalf.y + abs(pCf.r12) * pHalf.z
                val partTopY = pCf.position.y + pHalfExtY
                val currentFeetY = posBeforePart.y - halfHeight
                val stepRise = partTopY - currentFeetY
                if (stepRise in 0.05f..maxStepHeight) {
                    val candidatePos = Vec3(posBeforePart.x, partTopY + halfHeight + 0.02f, posBeforePart.z)
                    val candFeet = candidatePos + Vec3(0f, -halfHeight + radius, 0f)
                    var blocked = false
                    for (cIdx in nearbyParts.indices) {
                        val cp = nearbyParts[cIdx]
                        if (rigPartIds != null && cp.id in rigPartIds) continue
                        if (!cp.canCollide || cp.transparency >= 0.99f || isTerrainVoxelProxy(cp)) continue
                        if (!place.areCollisionGroupsCollidable(avatarCollisionGroup, cp.collisionGroup)) continue
                        val fp = PhysicsDynamicsSolver.collideSphereWithPart(candFeet, radius * 0.96f, cp)
                        if (fp != null && (fp.x * fp.x + fp.z * fp.z > 0.02f || fp.y < -0.02f)) {
                            blocked = true
                            break
                        }
                        for (sIdx in 0..1) {
                            val yOff = if (sIdx == 0) 0f else 1.1f * rigScale
                            val sp = Vec3(candidatePos.x, candidatePos.y + yOff, candidatePos.z)
                            val tp = PhysicsDynamicsSolver.collideSphereWithPart(sp, radius * 0.94f, cp)
                            if (tp != null && (tp.x * tp.x + tp.z * tp.z > 0.02f || tp.y < -0.02f)) {
                                blocked = true
                                break
                            }
                        }
                        if (blocked) break
                    }
                    if (!blocked) {
                        avatarPos = candidatePos
                        avatarVel = Vec3(avatarVel.x, 0f, avatarVel.z)
                        isGrounded = true
                        bestGroundPart = part
                        steppedUpThisTick = true
                        sidePushVec = Vec3.ZERO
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
                    val massP = PhysicsDynamicsSolver.partMass(part)
                    part.rotVelocity += PhysicsDynamicsSolver.applyWorldAngularImpulse(part, lever.cross(imp * massP), massP)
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
