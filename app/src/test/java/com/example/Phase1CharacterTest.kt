package com.example

import com.example.rbx.engine.ConsoleEntry
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.math.abs

class Phase1CharacterTest {

    private fun buildFlatFloorPlace(
        rigType: AvatarRigType = AvatarRigType.R6,
        workspaceExtraXml: String = "",
        rootExtraXml: String = ""
    ): RbxPlace {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties>
                    <string name="Name">SpawnFloor</string>
                    <bool name="Anchored">true</bool>
                    <bool name="CanCollide">true</bool>
                    <Vector3 name="size"><X>600</X><Y>2</Y><Z>600</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                $workspaceExtraXml
              </Item>
              $rootExtraXml
            </roblox>
        """.trimIndent()
        return RbxPlaceLoader.load("phase1_test", "Phase1Test", ByteArrayInputStream(xml.toByteArray()))
            .copy(avatarRigType = rigType)
    }

    @Test
    fun `real R6 and R15 character rigs create parts Motor6Ds and attachments and toggle cleanly`() {
        val rootExtra = """
            <Item class="StarterPlayer">
              <Properties><string name="Name">StarterPlayer</string></Properties>
              <Item class="StarterCharacterScripts">
                <Properties><string name="Name">StarterCharacterScripts</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">CharProbe</string>
                    <ProtectedString name="Source"><![CDATA[
local char = script.Parent
local hum = char:FindFirstChildOfClass("Humanoid")
char:SetAttribute("HasLeftArm", char:FindFirstChild("Left Arm") ~= nil)
char:SetAttribute("HasNeckMotor", char:FindFirstChild("Torso"):FindFirstChild("Neck") ~= nil)
char:SetAttribute("HasRightGrip", char:FindFirstChild("Right Arm"):FindFirstChild("RightGripAttachment") ~= nil)
char:SetAttribute("IsRootPart", hum.RootPart == char:FindFirstChild("HumanoidRootPart"))
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </Item>
        """.trimIndent()
        val place = buildFlatFloorPlace(AvatarRigType.R6, rootExtraXml = rootExtra)
        val physics = PhysicsWorld(place)
        val logs = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == ConsoleEntry.Level.ERROR) logs.add("$src: $msg")
        })

        runtime.startAllScripts()
        runtime.step(0.016f)

        val charModel = place.workspace.findFirstChild("Builder")
        assertNotNull("Local character model should exist in Workspace", charModel)
        assertEquals(true, charModel!!.attributes["HasLeftArm"])
        assertEquals(true, charModel.attributes["HasNeckMotor"])
        assertEquals(true, charModel.attributes["HasRightGrip"])
        assertEquals(true, charModel.attributes["IsRootPart"])
        assertTrue("R6 avatar limbs should be rendered", physics.buildAvatarLimbs().size >= 6)

        // Toggle to R15 at runtime
        physics.rigType = AvatarRigType.R15
        runtime.step(0.016f)
        assertNotNull("R15 LeftUpperArm should exist after toggle", charModel.findFirstChild("LeftUpperArm"))
        assertNotNull("R15 LeftLowerArm should exist after toggle", charModel.findFirstChild("LeftLowerArm"))
        assertNotNull("R15 LeftHand should exist after toggle", charModel.findFirstChild("LeftHand"))
        assertNotNull("R15 LeftShoulder Motor6D should exist", charModel.findFirstChild("LeftUpperArm")!!.findFirstChild("LeftShoulder"))
        assertTrue("R15 avatar limbs should render all 15 visible body parts", physics.buildAvatarLimbs().size >= 15)

        // Ensure character rig parts never leak into Workspace physics collision index
        val rigPartIds = physics.localCharacterRig!!.rigPartIds
        assertTrue("Character rig parts must not be in place.allParts", place.allParts.none { it.id in rigPartIds })
        assertTrue("Unexpected Luau errors: $logs", logs.isEmpty())
        runtime.stop()
    }

    @Test
    fun `Motor6D kinematics DesiredAngle and AnimationEngine drive real limb CFrames`() {
        val rootExtra = """
            <Item class="ServerScriptService">
              <Properties><string name="Name">ServerScriptService</string></Properties>
              <Item class="Script">
                <Properties>
                  <string name="Name">MotorScript</string>
                  <ProtectedString name="Source"><![CDATA[
local char = workspace:FindFirstChild("Builder")
local torso = char:FindFirstChild("Torso")
local neck = torso:FindFirstChild("Neck")
neck.MaxVelocity = 0.5
neck:SetDesiredAngle(0.8)

local seq = Instance.new("KeyframeSequence")
seq.Name = "WaveAnim"
local kf0 = Instance.new("Keyframe", seq)
kf0.Time = 0
local p0 = Instance.new("Pose", kf0)
p0.Name = "Left Arm"
p0.CFrame = CFrame.Angles(1.2, 0, 0)
local kf1 = Instance.new("Keyframe", seq)
kf1.Time = 1
local p1 = Instance.new("Pose", kf1)
p1.Name = "Left Arm"
p1.CFrame = CFrame.Angles(1.2, 0, 0)

local hum = char:FindFirstChildOfClass("Humanoid")
local track = hum:LoadAnimation(seq)
track.Looped = true
track:Play(0, 1, 1)
]]></ProtectedString>
                </Properties>
              </Item>
            </Item>
        """.trimIndent()
        val place = buildFlatFloorPlace(AvatarRigType.R6, rootExtraXml = rootExtra)
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })

        runtime.startAllScripts()
        val charModel = place.workspace.findFirstChild("Builder")!!
        val headBefore = charModel.findFirstChild("Head")!!.cframe
        val leftArmBefore = charModel.findFirstChild("Left Arm")!!.cframe

        repeat(20) {
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
            runtime.step(0.016f)
        }

        val torso = charModel.findFirstChild("Torso")!!
        val neck = torso.findFirstChild("Neck")!!
        assertTrue("Neck CurrentAngle should advance toward DesiredAngle 0.8 (got ${neck.currentAngle})", neck.currentAngle > 0.5f)
        val headAfter = charModel.findFirstChild("Head")!!.cframe
        assertFalse("Head CFrame must rotate when Neck Motor6D updates", headBefore == headAfter)

        val leftArmAfter = charModel.findFirstChild("Left Arm")!!.cframe
        assertFalse("AnimationEngine track should move real Left Arm CFrame", leftArmBefore == leftArmAfter)
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
        runtime.stop()
    }

    @Test
    fun `Humanoid signals MoveDirection HipHeight AutoRotate and NPC MoveTo work properly`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties>
                    <string name="Name">Floor</string>
                    <bool name="Anchored">true</bool>
                    <bool name="CanCollide">true</bool>
                    <Vector3 name="size"><X>600</X><Y>2</Y><Z>600</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Model">
                  <Properties><string name="Name">GuardNPC</string></Properties>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">HumanoidRootPart</string>
                      <bool name="Anchored">false</bool>
                      <Vector3 name="size"><X>2</X><Y>2</Y><Z>1</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>0</X><Y>4</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">Left Leg</string>
                      <bool name="Anchored">false</bool>
                      <Vector3 name="size"><X>1</X><Y>2</Y><Z>1</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>-0.5</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="Motor6D">
                    <Properties><string name="Name">Left Hip</string></Properties>
                  </Item>
                  <Item class="Humanoid">
                    <Properties>
                      <string name="Name">Humanoid</string>
                      <float name="WalkSpeed">24</float>
                    </Properties>
                  </Item>
                </Item>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">HumanoidSignalsTest</string>
                    <ProtectedString name="Source"><![CDATA[
local char = workspace:FindFirstChild("Builder")
local hum = char:FindFirstChildOfClass("Humanoid")
hum.StateChanged:Connect(function(oldSt, newSt)
    char:SetAttribute("LastState", newSt)
end)
hum.Running:Connect(function(spd)
    if spd > 1 then
        char:SetAttribute("RanSpeed", spd)
    end
end)
hum.Jumping:Connect(function(active)
    if active then
        char:SetAttribute("DidJump", true)
    end
end)

local npc = workspace:FindFirstChild("GuardNPC")
local npcHum = npc:FindFirstChildOfClass("Humanoid")
npcHum.MoveToFinished:Connect(function(reached)
    npc:SetAttribute("MoveReached", reached)
end)
npcHum:MoveTo(Vector3.new(10, 4, 0))
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("hum_sig_test", "HumSig", ByteArrayInputStream(xml.toByteArray()))
            .copy(avatarRigType = AvatarRigType.R15)
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })

        // Wire GuardNPC Motor6D Part0/Part1 cleanly
        val npc = place.workspace.findFirstChild("GuardNPC")!!
        val npcHrp = npc.findFirstChild("HumanoidRootPart")!!
        val npcLeg = npc.findFirstChild("Left Leg")!!
        npc.primaryPart = npcHrp
        npc.findFirstChild("Left Hip")!!.apply {
            part0 = npcHrp
            part1 = npcLeg
            c0 = CFrame.fromTranslation(-0.5f, -1f, 0f)
            c1 = CFrame.fromTranslation(0f, 1f, 0f)
        }

        runtime.startAllScripts()

        // Land player avatar onto floor first
        repeat(60) {
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
            runtime.step(0.016f)
        }
        assertTrue("Avatar should be grounded", physics.isGrounded)

        // Move forward -> MoveDirection non-zero, AutoRotate rotates yaw, Running signal fires
        val startYaw = physics.avatarYawRad
        repeat(20) {
            physics.step(0.016f, moveInputX = 1f, moveInputY = 0f, cameraYawRad = 0f, jumpRequested = false, isFreeCam = false)
            runtime.step(0.016f)
        }
        assertTrue("MoveDirection should be non-zero while moving", physics.moveDirection.length() > 0.5f)
        assertTrue("AutoRotate should rotate yaw toward X movement", abs(physics.avatarYawRad - startYaw) > 0.2f)

        // Jump -> Jumping signal fires
        physics.step(0.016f, moveInputX = 0f, moveInputY = 0f, cameraYawRad = 0f, jumpRequested = true, isFreeCam = false)
        runtime.step(0.016f)

        // Advance simulation so NPC reaches X=10 at WalkSpeed=24 (~0.5s)
        repeat(45) {
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
            runtime.step(0.016f)
        }

        val charModel = place.workspace.findFirstChild("Builder")!!
        val hum = charModel.findFirstChildOfClass("Humanoid")!!
        assertTrue("Humanoid hipHeight should default to ~2.0 for R15", hum.humanoidHipHeight >= 1.5f)
        assertEquals(true, charModel.attributes["DidJump"])
        assertTrue(((charModel.attributes["RanSpeed"] as? Double) ?: 0.0) > 1.0)
        assertEquals(true, npc.attributes["MoveReached"])
        assertTrue("NPC HRP should have moved near X=10 (got ${npcHrp.cframe.position.x})", npcHrp.cframe.position.x > 8.0f)

        // Test 8-second MoveToFinished timeout with unreachable target while staying on large floor
        var timedOutReached: Boolean? = null
        physics.onMoveToFinished = { timedOutReached = it }
        physics.moveTo(Vec3(5000f, 4f, 0f))
        repeat(540) {
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertEquals(false, timedOutReached)

        assertTrue("Unexpected errors: $errors", errors.isEmpty())
        runtime.stop()
    }

    @Test
    fun `appearance BodyColors Shirt Pants Accessories HumanoidDescription ScaleTo and custom face work`() {
        val rootExtra = """
            <Item class="ServerScriptService">
              <Properties><string name="Name">ServerScriptService</string></Properties>
              <Item class="Script">
                <Properties>
                  <string name="Name">AppearanceScript</string>
                  <ProtectedString name="Source"><![CDATA[
local Players = game:GetService("Players")
local char = workspace:FindFirstChild("Builder")
local hum = char:FindFirstChildOfClass("Humanoid")

local desc = Players:GetHumanoidDescriptionFromUserId(42)
desc.HeadColor = Color3.fromRGB(255, 180, 120)
desc.TorsoColor = Color3.fromRGB(30, 90, 200)
desc.Shirt = 112233
desc.Pants = 445566
desc.Face = 778899
hum:ApplyDescription(desc)

local hat = Instance.new("Accessory")
hat.Name = "VikingHelm"
local handle = Instance.new("Part", hat)
handle.Name = "Handle"
handle.Size = Vector3.new(1.5, 1.0, 1.5)
local att = Instance.new("Attachment", handle)
att.Name = "HatAttachment"
att.Position = Vector3.new(0, -0.25, 0)
hum:AddAccessory(hat)

hum:ScaleTo(2.0)

local npcModel = Players:CreateHumanoidModelFromDescription(desc, Enum.HumanoidRigType.R6)
npcModel.Name = "ClonedHero"
npcModel.Parent = workspace
npcModel:ScaleTo(1.5)
char:SetAttribute("NpcScale", npcModel:GetScale())
char:SetAttribute("AppliedShirt", hum:GetAppliedDescription().Shirt)
]]></ProtectedString>
                </Properties>
              </Item>
            </Item>
        """.trimIndent()
        val place = buildFlatFloorPlace(AvatarRigType.R15, rootExtraXml = rootExtra)
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })

        runtime.startAllScripts()
        runtime.step(0.016f)

        val charModel = place.workspace.findFirstChild("Builder")!!
        val head = charModel.findFirstChild("Head")!!
        val upperTorso = charModel.findFirstChild("UpperTorso")!!
        val leftLowerLeg = charModel.findFirstChild("LeftLowerLeg")!!

        // Verify BodyColors applied to parts
        assertEquals(255f / 255f, head.color.r, 0.02f)
        assertEquals(30f / 255f, upperTorso.color.r, 0.02f)

        // Verify Shirt & Pants texture applied
        assertEquals("rbxassetid://112233", upperTorso.textureId)
        assertEquals("rbxassetid://445566", leftLowerLeg.textureId)

        // Verify custom face disables procedural smile overlay
        val limbs = physics.buildAvatarLimbs()
        val headLimb = limbs.firstOrNull { it.textureId == "rbxassetid://778899" }
        assertNotNull("Custom face texture should be on Head AvatarLimbRender", headLimb)
        assertFalse("Procedural smile (isHead) must be false when custom face texture is set", headLimb!!.isHead)

        // Verify Accessory aligned to HatAttachment + rendered + AccessoryWeld created
        val helm = charModel.findFirstChild("VikingHelm")!!
        val helmHandle = helm.findFirstChild("Handle")!!
        assertNotNull("AccessoryWeld should bind Accessory Handle to Head", helmHandle.findFirstChild("AccessoryWeld"))
        assertTrue("Accessory Handle should align above Head", helmHandle.cframe.position.y > head.cframe.position.y)
        assertTrue("VikingHelm Handle should be rendered in AvatarLimbRender", limbs.any {
            abs(it.cframe.position.y - helmHandle.cframe.position.y) < 0.05f &&
                abs(it.size.x - helmHandle.size.x) < 0.05f
        })

        // Verify ScaleTo(2.0) scaled parts and HipHeight
        assertEquals(2.0f, charModel.modelScale, 0.01f)
        assertTrue("R15 HipHeight at 2x scale should be ~4.0 (got ${physics.hipHeight})", abs(physics.hipHeight - 4.0f) < 0.2f)
        assertTrue("Head size should be ~2x", head.size.y > 2.0f)

        // Verify Players:CreateHumanoidModelFromDescription & Model:ScaleTo
        val clonedHero = place.workspace.findFirstChild("ClonedHero")
        assertNotNull("CreateHumanoidModelFromDescription should spawn R6 rig", clonedHero)
        assertNotNull(clonedHero!!.findFirstChild("Left Arm"))
        assertEquals(1.5, charModel.attributes["NpcScale"] as Double, 0.01)
        assertEquals(112233.0, charModel.attributes["AppliedShirt"] as Double, 0.1)

        // Default rig without custom face preserves procedural smile (isHead = true)
        val plainPlace = buildFlatFloorPlace(AvatarRigType.R6)
        val plainPhys = PhysicsWorld(plainPlace)
        val plainLimbs = plainPhys.buildAvatarLimbs()
        assertTrue("Default avatar head without custom face decal should keep isHead = true", plainLimbs.any { it.isHead })

        assertTrue("Unexpected errors: $errors", errors.isEmpty())
        runtime.stop()
    }

    @Test
    fun `StarterCharacter model clones into Workspace with custom parts and inherits StarterPlayer appearance`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="StarterPlayer">
                <Properties><string name="Name">StarterPlayer</string></Properties>
                <Item class="Model">
                  <Properties><string name="Name">StarterCharacter</string></Properties>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">HumanoidRootPart</string>
                      <bool name="Anchored">false</bool>
                      <Vector3 name="size"><X>2</X><Y>2</Y><Z>1</Z></Vector3>
                    </Properties>
                  </Item>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">UpperTorso</string>
                      <bool name="Anchored">false</bool>
                      <Vector3 name="size"><X>2.4</X><Y>1.5</Y><Z>1.2</Z></Vector3>
                    </Properties>
                  </Item>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">CustomWing</string>
                      <bool name="Anchored">false</bool>
                      <Vector3 name="size"><X>3</X><Y>1</Y><Z>0.4</Z></Vector3>
                    </Properties>
                  </Item>
                  <Item class="Humanoid">
                    <Properties>
                      <string name="Name">Humanoid</string>
                      <float name="WalkSpeed">32</float>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()
        val place = RbxPlaceLoader.load("sc_test", "StarterCharTest", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })

        runtime.startAllScripts()
        runtime.step(0.016f)

        val charModel = place.workspace.findFirstChild("Builder")!!
        assertNotNull("StarterCharacter custom part CustomWing must be cloned", charModel.findFirstChild("CustomWing"))
        assertEquals(32f, physics.walkSpeed, 0.01f)
        assertEquals(AvatarRigType.R15, physics.rigType)
        assertTrue("CustomWing should be excluded from collision index", place.allParts.none { it.name == "CustomWing" })
        assertTrue("Unexpected errors: $errors", errors.isEmpty())
        runtime.stop()
    }
}
