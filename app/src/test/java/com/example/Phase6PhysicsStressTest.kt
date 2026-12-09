package com.example

import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.CFrame
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

class Phase6PhysicsStressTest {

    private fun resolvePlaceFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/places/$name"),
            File("app/src/main/assets/places/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Could not find bundled place '$name'")
    }

    private fun loadBundledPlace(name: String): RbxPlace =
        FileInputStream(resolvePlaceFile(name)).use { RbxPlaceLoader.load(name, name, it) }

    private fun newEmptyPlace(name: String = "PhysStress"): RbxPlace {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
            </roblox>
        """.trimIndent()
        return RbxPlaceLoader.load(name, name, ByteArrayInputStream(xml.toByteArray()))
    }

    private fun addPart(
        place: RbxPlace,
        id: String,
        pos: Vec3,
        size: Vec3,
        anchored: Boolean = true,
        canCollide: Boolean = true,
        shape: PartShape = PartShape.Block,
        material: RbxMaterial = RbxMaterial.Plastic,
        className: String = "Part",
        cf: CFrame? = null
    ): RbxInstance {
        val p = RbxInstance(id = id, className = className, name = id).apply {
            this.anchored = anchored
            this.canCollide = canCollide
            this.shape = shape
            this.material = material
            this.size = size
            this.cframe = cf ?: CFrame.fromTranslation(pos.x, pos.y, pos.z)
            this.cachedBoundingRadius = size.length() * 0.5f
            if (className == "Seat" || className == "VehicleSeat") isSeat = true
        }
        place.workspace.addChild(p)
        place.registerSubtree(p)
        place.allParts.add(p)
        if (anchored) place.staticPhysicsRevision++
        return p
    }

    private fun addBaseplate(place: RbxPlace): RbxInstance =
        addPart(place, "Baseplate", Vec3(0f, -2f, 0f), Vec3(400f, 4f, 400f), anchored = true)

    private fun assertFiniteVec(label: String, v: Vec3) {
        assertTrue("$label must be finite, was $v", v.x.isFinite() && v.y.isFinite() && v.z.isFinite())
    }

    // -------------------------------------------------------------------------
    // 1. Stacking stress test
    // -------------------------------------------------------------------------

    @Test
    fun `stacking 6 dynamic boxes on baseplate settles stably without sinking or exploding`() {
        val place = newEmptyPlace("StackStress")
        addBaseplate(place) // top at y = 0

        val boxH = 2f
        val boxes = (0 until 6).map { i ->
            addPart(
                place,
                id = "Box_$i",
                pos = Vec3(0f, 1.05f + i * (boxH + 0.05f), 0f),
                size = Vec3(4f, boxH, 4f),
                anchored = false
            )
        }

        val pw = PhysicsWorld(place)
        // Step 4 seconds at 60 Hz
        repeat(240) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }

        for ((i, box) in boxes.withIndex()) {
            assertFiniteVec("Box_$i pos", box.cframe.position)
            assertFiniteVec("Box_$i vel", box.velocity)
            val expectedCenterY = 1.0f + i * boxH
            val actualY = box.cframe.position.y
            assertTrue(
                "Box_$i should stay near stacked height $expectedCenterY, got $actualY",
                abs(actualY - expectedCenterY) < 0.45f
            )
            assertTrue(
                "Box_$i should remain near center X/Z without toppling, got ${box.cframe.position}",
                abs(box.cframe.position.x) < 0.6f && abs(box.cframe.position.z) < 0.6f
            )
            assertTrue(
                "Box_$i should settle with low speed, got ${box.velocity.length()}",
                box.velocity.length() < 1.5f
            )
        }
    }

    // -------------------------------------------------------------------------
    // 2. Constraints stress tests: Hinge (motor & passive), Rope, Spring, Motor6D
    // -------------------------------------------------------------------------

    @Test
    fun `hinge constraint motorized and passive pivot remain pinned and functional`() {
        val place = newEmptyPlace("HingeStress")
        addBaseplate(place)

        // 2a: Motorized hinge rotating an arm continuously
        val anchor = addPart(place, "HingeAnchor", Vec3(0f, 10f, 0f), Vec3(2f, 2f, 2f), anchored = true)
        val blade = addPart(place, "HingeBlade", Vec3(0f, 13f, 0f), Vec3(1f, 6f, 1f), anchored = false)
        val a0 = RbxInstance("HA0", "Attachment", "HA0").apply { cframe = CFrame.IDENTITY }
        val a1 = RbxInstance("HA1", "Attachment", "HA1").apply { cframe = CFrame.fromTranslation(0f, -3f, 0f) }
        anchor.addChild(a0)
        blade.addChild(a1)
        val hingeMotor = RbxInstance("HingeMotor", "HingeConstraint", "HingeMotor").apply {
            attachment0 = a0
            attachment1 = a1
            actuatorType = "Motor"
            angularVelocityScalar = 4.0f
            constraintEnabled = true
        }
        anchor.addChild(hingeMotor)
        place.constraints.add(hingeMotor)

        // 2b: Passive hinge arm suspended horizontally from a separate anchor
        val pAnchor = addPart(place, "PassiveAnchor", Vec3(20f, 14f, 0f), Vec3(2f, 2f, 2f), anchored = true)
        val pArm = addPart(place, "PassiveArm", Vec3(20f, 11f, 0f), Vec3(1f, 6f, 1f), anchored = false)
        val pa0 = RbxInstance("PA0", "Attachment", "PA0").apply { cframe = CFrame.IDENTITY }
        val pa1 = RbxInstance("PA1", "Attachment", "PA1").apply { cframe = CFrame.fromTranslation(0f, 3f, 0f) }
        pAnchor.addChild(pa0)
        pArm.addChild(pa1)
        val hingePassive = RbxInstance("HingePassive", "HingeConstraint", "HingePassive").apply {
            attachment0 = pa0
            attachment1 = pa1
            actuatorType = "None"
            constraintEnabled = true
        }
        pAnchor.addChild(hingePassive)
        place.constraints.add(hingePassive)

        val pw = PhysicsWorld(place)
        val startUp = blade.cframe.upVector
        repeat(60) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }

        // Motorized blade must rotate and stay pinned to anchor (distance to pivot == ~3 studs)
        assertFiniteVec("HingeBlade pos", blade.cframe.position)
        val dotUp = blade.cframe.upVector.dot(startUp)
        assertTrue("Motorized HingeConstraint should rotate blade orientation, dot=$dotUp", dotUp < 0.85f)
        val bladePivotWorld = a1.resolveWorldCFrame().position
        assertTrue(
            "Motorized HingeConstraint attachments should remain aligned, dist=${(bladePivotWorld - a0.resolveWorldCFrame().position).length()}",
            (bladePivotWorld - a0.resolveWorldCFrame().position).length() < 0.35f
        )

        // Passive hinge attachment must remain pinned to pivot (not fall straight to floor!)
        val passiveDist = (pa1.resolveWorldCFrame().position - pa0.resolveWorldCFrame().position).length()
        assertTrue(
            "Passive HingeConstraint must keep attachment1 pinned to attachment0, dist=$passiveDist",
            passiveDist < 0.6f
        )
    }

    @Test
    fun `rope constraint enforces maximum tether length under gravity`() {
        val place = newEmptyPlace("RopeStress")
        addBaseplate(place)

        val anchor = addPart(place, "RopeTop", Vec3(0f, 30f, 0f), Vec3(2f, 2f, 2f), anchored = true)
        val bob = addPart(place, "RopeBob", Vec3(6f, 28f, 0f), Vec3(2f, 2f, 2f), anchored = false)
        val a0 = RbxInstance("RA0", "Attachment", "RA0").apply { cframe = CFrame.IDENTITY }
        val a1 = RbxInstance("RA1", "Attachment", "RA1").apply { cframe = CFrame.IDENTITY }
        anchor.addChild(a0)
        bob.addChild(a1)
        val rope = RbxInstance("Rope", "RopeConstraint", "Rope").apply {
            attachment0 = a0
            attachment1 = a1
            ropeLength = 8f
            constraintEnabled = true
        }
        anchor.addChild(rope)
        place.constraints.add(rope)

        val pw = PhysicsWorld(place)
        var maxDist = 0f
        repeat(180) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
            val d = (a1.resolveWorldCFrame().position - a0.resolveWorldCFrame().position).length()
            if (d > maxDist) maxDist = d
            assertFiniteVec("RopeBob pos", bob.cframe.position)
        }

        assertTrue("Rope max distance should stay close to ropeLength=8, got $maxDist", maxDist <= 8.35f)
        assertTrue("Rope bob should remain suspended well above floor, y=${bob.cframe.position.y}", bob.cframe.position.y > 20f)
    }

    @Test
    fun `spring constraint oscillates and damps smoothly toward equilibrium`() {
        val place = newEmptyPlace("SpringStress")
        addBaseplate(place)

        val anchor = addPart(place, "SpringAnchor", Vec3(0f, 30f, 0f), Vec3(2f, 2f, 2f), anchored = true)
        val weight = addPart(place, "SpringWeight", Vec3(0f, 16f, 0f), Vec3(2f, 2f, 2f), anchored = false)
        val a0 = RbxInstance("SA0", "Attachment", "SA0").apply { cframe = CFrame.IDENTITY }
        val a1 = RbxInstance("SA1", "Attachment", "SA1").apply { cframe = CFrame.IDENTITY }
        anchor.addChild(a0)
        weight.addChild(a1)
        val spring = RbxInstance("Spring", "SpringConstraint", "Spring").apply {
            attachment0 = a0
            attachment1 = a1
            springFreeLength = 6f
            springStiffness = 650f
            springDamping = 48f
            constraintEnabled = true
        }
        anchor.addChild(spring)
        place.constraints.add(spring)

        val pw = PhysicsWorld(place)
        repeat(300) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }

        assertFiniteVec("SpringWeight pos", weight.cframe.position)
        val stretch = (anchor.cframe.position - weight.cframe.position).length()
        assertTrue("Spring should hold weight near equilibrium (7..14 studs), got $stretch", stretch in 6.5f..14f)
        assertTrue("Damped spring should settle below 3 stud/s speed, got ${weight.velocity.length()}", weight.velocity.length() < 3.0f)
    }

    @Test
    fun `motor6d drives desired angle and follows parent part cleanly`() {
        val place = newEmptyPlace("MotorStress")
        addBaseplate(place)

        val hub = addPart(place, "MotorHub", Vec3(0f, 10f, 0f), Vec3(2f, 2f, 2f), anchored = true)
        val limb = addPart(place, "MotorLimb", Vec3(0f, 10f, 0f), Vec3(1f, 4f, 1f), anchored = false)
        val motor = RbxInstance("TurretMotor", "Motor6D", "TurretMotor").apply {
            part0 = hub
            part1 = limb
            c0 = CFrame.fromTranslation(0f, 1f, 0f)
            c1 = CFrame.fromTranslation(0f, -2f, 0f)
            desiredAngle = (PI * 0.5).toFloat()
            maxVelocity = 0.08f
            constraintEnabled = true
        }
        hub.addChild(motor)
        place.constraints.add(motor)

        val pw = PhysicsWorld(place)
        repeat(60) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }

        assertEquals((PI * 0.5).toFloat(), motor.currentAngle, 0.05f)
        assertTrue("Motor6D limb up vector should rotate ~90 deg from vertical", abs(limb.cframe.upVector.y) < 0.2f)
    }

    // -------------------------------------------------------------------------
    // 3. Seats and VehicleSeat stress test
    // -------------------------------------------------------------------------

    @Test
    fun `seat and vehicleseat allow boarding driving steering and clean jump exit`() {
        val place = newEmptyPlace("VehicleStress")
        addBaseplate(place)

        // Regular seat
        val bench = addPart(
            place, "BenchSeat", Vec3(0f, 1.0f, 0f), Vec3(2f, 1f, 2f),
            anchored = true, className = "Seat"
        )
        // VehicleSeat with welded bumper chassis
        val vSeat = addPart(
            place, "CarSeat", Vec3(20f, 1.0f, 0f), Vec3(3f, 1f, 4f),
            anchored = false, className = "VehicleSeat"
        ).apply {
            maxSpeed = 40f
            turnSpeed = 2f
        }
        val chassis = addPart(
            place, "Chassis", Vec3(20f, 0.6f, -3.5f), Vec3(5f, 1.0f, 3f),
            anchored = false
        )
        val weld = RbxInstance("ChassisWeld", "WeldConstraint", "ChassisWeld").apply {
            part0 = vSeat
            part1 = chassis
            constraintEnabled = true
        }
        vSeat.addChild(weld)
        place.constraints.add(weld)

        val pw = PhysicsWorld(place)
        pw.teleportAvatarTo(Vec3(0f, 3.8f, 0f))
        repeat(20) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue("Avatar should sit on touched Seat", pw.isSeated)
        assertEquals(bench, pw.seatedPart)
        assertEquals("Seated", pw.getHumanoidState())

        // Jump to exit seat; should stay unseated during exit cooldown
        pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = true, isFreeCam = false)
        assertFalse("Jumping should exit seat", pw.isSeated)
        repeat(5) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertFalse("Cooldown should prevent immediate re-sitting", pw.isSeated)

        // Board VehicleSeat
        pw.teleportAvatarTo(Vec3(20f, 3.8f, 0f))
        repeat(15) {
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertEquals(vSeat, pw.seatedPart)

        val startCarPos = vSeat.cframe.position
        // Drive forward & steer for 1 second
        repeat(60) {
            pw.step(1f / 60f, 0.5f, 1.0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        val movedDist = (vSeat.cframe.position - startCarPos).length()
        assertTrue("VehicleSeat should advance forward under throttle, moved=$movedDist", movedDist > 12f)
        val chassisGap = (chassis.cframe.position - vSeat.cframe.position).length()
        assertTrue("Welded chassis should stay locked ~3.5 studs from VehicleSeat, gap=$chassisGap", abs(chassisGap - 3.5f) < 0.8f)

        // Jump off VehicleSeat
        pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = true, isFreeCam = false)
        assertFalse(pw.isSeated)
        assertEquals(0f, vSeat.throttleFloat, 0.01f)
    }

    // -------------------------------------------------------------------------
    // 4. Moving platforms (horizontal, ascending/descending elevator, rotating)
    // -------------------------------------------------------------------------

    @Test
    fun `moving platform carries avatar horizontally and across vertical elevator cycles`() {
        val place = newEmptyPlace("MovingPlatformStress")
        addBaseplate(place)

        val platform = addPart(
            place, "MoverPlat", Vec3(0f, 10f, 0f), Vec3(12f, 2f, 12f), anchored = true
        )
        val pw = PhysicsWorld(place)
        pw.teleportAvatarTo(Vec3(0f, 14.5f, 0f))
        repeat(20) { pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false) }
        assertTrue("Avatar should start grounded on platform", pw.isGrounded)

        // Translate horizontally (+20 X) and descend (-5 Y) over 60 frames
        repeat(60) {
            platform.cframe = platform.cframe.copy(
                position = platform.cframe.position + Vec3(20f / 60f, -5f / 60f, 0f)
            )
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue("Avatar should remain carried X close to platform X=20, was ${pw.avatarPos.x}", abs(pw.avatarPos.x - 20f) < 1.2f)
        assertTrue("Avatar should remain grounded on descending platform", pw.isGrounded)
        val platformTop = platform.cframe.position.y + 1f
        assertTrue("Avatar feet should stay on top of descending platform (avatarY=${pw.avatarPos.y}, top=$platformTop)", abs(pw.avatarPos.y - (platformTop + 3.0f)) < 0.8f)

        // Now ascend (+8 Y) and move in Z (+12 Z) over 60 frames
        repeat(60) {
            platform.cframe = platform.cframe.copy(
                position = platform.cframe.position + Vec3(0f, 8f / 60f, 12f / 60f)
            )
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue("Avatar should remain carried Z close to 12, was ${pw.avatarPos.z}", abs(pw.avatarPos.z - 12f) < 1.2f)
        assertTrue("Avatar should rise with ascending elevator, y=${pw.avatarPos.y}", pw.avatarPos.y > 15f)

        // Rotating turntable carry: stand off-center (+4, 0) on platform and rotate 90 deg around Y
        pw.teleportAvatarTo(Vec3(platform.cframe.position.x + 4f, platform.cframe.position.y + 4.0f, platform.cframe.position.z))
        repeat(15) { pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false) }
        assertTrue("Avatar should be grounded on turntable", pw.isGrounded)
        val startYaw = pw.avatarYawRad
        val dAngle = (PI * 0.5 / 60.0).toFloat()
        repeat(60) {
            platform.cframe = platform.cframe * CFrame.fromAnglesXYZ(0f, dAngle, 0f)
            pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        val relAfterRot = pw.avatarPos - platform.cframe.position
        assertTrue(
            "Rotating platform should orbit avatar off-center from +X toward -Z (rel=$relAfterRot)",
            abs(relAfterRot.x) < 1.0f && relAfterRot.z < -2.5f
        )
        assertTrue(
            "Rotating platform should turn avatarYawRad by ~PI/2 (start=$startYaw, end=${pw.avatarYawRad})",
            abs(pw.avatarYawRad - startYaw) > 1.0f
        )
    }

    // -------------------------------------------------------------------------
    // 5. Phase 1 Character Rework Re-tests: Slopes, Stairs, Water, Ladders (R6 & R15)
    // -------------------------------------------------------------------------

    @Test
    fun `avatar climbs wedge slope cleanly for both R6 and R15`() {
        for (rig in listOf(AvatarRigType.R6, AvatarRigType.R15)) {
            val place = newEmptyPlace("Slope_$rig")
            addBaseplate(place)
            // Wedge ramp: 20 studs long (Z), 8 studs high (Y), rising toward -Z
            val ramp = addPart(
                place, "Ramp", Vec3(0f, 4f, -15f), Vec3(10f, 8f, 20f),
                anchored = true, shape = PartShape.Wedge,
                cf = CFrame.fromTranslation(0f, 4f, -15f) * CFrame.fromAnglesXYZ(0f, PI.toFloat(), 0f)
            )
            // Top landing platform
            addPart(place, "Landing", Vec3(0f, 7.5f, -31f), Vec3(12f, 1f, 12f), anchored = true)

            val pw = PhysicsWorld(place).apply { rigType = rig }
            pw.teleportAvatarTo(Vec3(0f, 4.0f, 2f))
            repeat(15) { pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false) }
            assertTrue("Should be grounded before ramp ($rig)", pw.isGrounded)

            // Walk forward (-Z when cameraYawRad == 0) up the rotated wedge onto landing (z = -25..-37)
            var peakY = pw.avatarPos.y
            repeat(115) {
                pw.step(1f / 60f, 0f, 1f, 0f, jumpRequested = false, isFreeCam = false)
                if (pw.avatarPos.y > peakY) peakY = pw.avatarPos.y
            }
            assertTrue(
                "Avatar ($rig) should climb up wedge ramp near y >= 9 (avatarPos=${pw.avatarPos}, peakY=$peakY)",
                pw.avatarPos.y >= 9.0f && pw.avatarPos.z < -20f
            )
            assertNotNull(ramp)
        }
    }

    @Test
    fun `avatar walks smoothly up realistic roblox staircase without snagging`() {
        val place = newEmptyPlace("StairStress")
        addBaseplate(place)

        // 8 steps climbing toward -Z: each step rise = 1.0 stud, tread = 2.0 studs
        for (i in 0 until 8) {
            addPart(
                place,
                id = "Step_$i",
                pos = Vec3(0f, 0.5f + i * 0.5f, -4f - i * 2.0f),
                size = Vec3(8f, 1.0f + i * 1.0f, 2.2f),
                anchored = true
            )
        }

        val pw = PhysicsWorld(place)
        pw.teleportAvatarTo(Vec3(0f, 3.8f, 0f))
        repeat(15) { pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false) }
        assertTrue(pw.isGrounded)

        repeat(56) {
            pw.step(1f / 60f, 0f, 1f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue(
            "Avatar should walk up staircase onto upper steps (expected y >= 9.5, z <= -14; actual=${pw.avatarPos})",
            pw.avatarPos.y >= 9.5f && pw.avatarPos.z <= -14f
        )
    }

    @Test
    fun `avatar swims in both part water and voxel water and can jump out`() {
        // Part water test
        val place = newEmptyPlace("PartWaterStress")
        addBaseplate(place)
        addPart(
            place, "PoolWater", Vec3(0f, 5f, 0f), Vec3(40f, 10f, 40f),
            anchored = true, canCollide = false, material = RbxMaterial.Water
        )
        val pw = PhysicsWorld(place)
        pw.teleportAvatarTo(Vec3(0f, 6f, 0f))
        repeat(90) {
            pw.step(1f / 60f, 0f, 0.5f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue("Avatar should be in Swimming state in part water", pw.isSwimming)
        assertEquals("Swimming", pw.getHumanoidState())
        assertTrue("Buoyancy should keep avatar near water surface (top=10), was y=${pw.avatarPos.y}", pw.avatarPos.y > 7.0f)

        // Smooth voxel water test
        val vPlace = newEmptyPlace("VoxelWaterStress")
        addBaseplate(vPlace)
        val terrainInst = RbxInstance("Terrain", "Terrain", "Terrain")
        vPlace.workspace.addChild(terrainInst)
        vPlace.registerSubtree(terrainInst)
        vPlace.terrainVoxelEngine.fillBlock(
            CFrame.fromTranslation(0f, 6f, 0f),
            Vec3(28f, 12f, 28f),
            RbxMaterial.Water
        )
        vPlace.terrainVoxelEngine.getChunkMeshes()

        val vPw = PhysicsWorld(vPlace)
        vPw.teleportAvatarTo(Vec3(0f, 6f, 0f))
        repeat(60) {
            vPw.step(1f / 60f, 0f, 0.4f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue("Avatar should swim in smooth voxel water", vPw.isSwimming)
        assertTrue("Voxel water buoyancy should keep avatar afloat, y=${vPw.avatarPos.y}", vPw.avatarPos.y > 4.0f)
    }

    @Test
    fun `avatar climbs TrussPart ladder to top platform and supports jump-off`() {
        val place = newEmptyPlace("LadderStress")
        addBaseplate(place)

        // Truss ladder along Z = -4 from y = 0..16
        addPart(
            place, "ClimbTruss", Vec3(0f, 8f, -4f), Vec3(2f, 16f, 2f),
            anchored = true, className = "TrussPart"
        )
        // Top catwalk just past ladder
        addPart(place, "TopCatwalk", Vec3(0f, 15.5f, -9f), Vec3(8f, 1f, 8f), anchored = true)

        val pw = PhysicsWorld(place)
        pw.teleportAvatarTo(Vec3(0f, 3.8f, -1.8f))
        repeat(10) { pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false) }

        var sawClimbing = false
        repeat(100) {
            pw.step(1f / 60f, 0f, 1f, 0f, jumpRequested = false, isFreeCam = false)
            if (pw.isClimbing) sawClimbing = true
        }
        assertTrue("Avatar walking into TrussPart should enter Climbing state", sawClimbing)
        assertTrue("Avatar should climb near/onto top ledge (y >= 15), got y=${pw.avatarPos.y}", pw.avatarPos.y >= 15.0f)

        // Test jump-off mid-climb
        pw.teleportAvatarTo(Vec3(0f, 8f, -2.2f))
        repeat(10) { pw.step(1f / 60f, 0f, 1f, 0f, jumpRequested = false, isFreeCam = false) }
        assertTrue("Should be climbing mid-truss", pw.isClimbing)
        pw.step(1f / 60f, 0f, 0f, 0f, jumpRequested = true, isFreeCam = false)
        assertFalse("Jump request should detach from ladder climb", pw.isClimbing)
    }

    // -------------------------------------------------------------------------
    // 6. Real bundled places stability stress tests
    // -------------------------------------------------------------------------

    @Test
    fun `real bundled maps stay stable across 180 physics frames with movement and jumps`() {
        for (name in listOf("classic_crossroads.rbxlx", "neon_ascent_obby.rbxlx", "Hm...rbxl", "some game.rbxl")) {
            val place = loadBundledPlace(name)
            val pw = PhysicsWorld(place)
            repeat(180) { frame ->
                val jump = (frame == 45 || frame == 110)
                val mx = if (frame in 60..120) 0.4f else 0f
                val my = if (frame < 140) 0.8f else 0f
                pw.step(1f / 60f, mx, my, 0f, jumpRequested = jump, isFreeCam = false)
                assertFiniteVec("$name avatarPos", pw.avatarPos)
                assertFiniteVec("$name avatarVel", pw.avatarVel)
            }
            for (p in place.allParts) {
                if (!p.anchored) {
                    assertFiniteVec("$name part ${p.name} pos", p.cframe.position)
                    assertFiniteVec("$name part ${p.name} vel", p.velocity)
                }
            }
        }
    }
}
