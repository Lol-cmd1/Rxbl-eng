package com.example

import com.example.rbx.engine.BeamTrailSystem
import com.example.rbx.engine.LuauBytecodeInspector
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.BrickColors
import com.example.rbx.model.CFrame
import com.example.rbx.model.Vec3
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class RbxPhysicsAnimationAndVfxTest {

    @Test
    fun testBrickColorLookupAndCFrameMultiply() {
        val blue = BrickColors.colorFromId(23)
        assertTrue(blue.b > blue.r)
        val cf = CFrame.fromTranslation(1f, 2f, 3f) * CFrame.fromTranslation(4f, 5f, 6f)
        assertEquals(5f, cf.position.x, 0.001f)
        assertEquals(7f, cf.position.y, 0.001f)
        assertEquals(9f, cf.position.z, 0.001f)
    }

    @Test
    fun testAdaptiveR6AndR15AvatarLimbs() {
        val xmlR6 = """
            <roblox version="4">
              <Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties></Item>
              <Item class="StarterPlayer"><Properties><token name="GameAvatarType">0</token></Properties></Item>
            </roblox>
        """.trimIndent()
        val placeR6 = RbxPlaceLoader.load("r6", "R6 Test", ByteArrayInputStream(xmlR6.toByteArray()))
        assertEquals(AvatarRigType.R6, placeR6.avatarRigType)
        val physics = PhysicsWorld(placeR6)
        assertEquals(6, physics.buildAvatarLimbs().size)

        physics.rigType = AvatarRigType.R15
        assertEquals(15, physics.buildAvatarLimbs().size)
    }

    @Test
    fun testDynamicRigidBodyConstraintsAndWaterSwimming() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part" referent="FLOOR">
                  <Properties>
                    <string name="Name">Floor</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>120</X><Y>2</Y><Z>120</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>-1</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part" referent="WATER">
                  <Properties>
                    <string name="Name">Pool</string>
                    <bool name="Anchored">true</bool>
                    <bool name="CanCollide">false</bool>
                    <token name="Material">2048</token>
                    <Vector3 name="size"><X>20</X><Y>8</Y><Z>20</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>4</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part" referent="BOUNCE_BALL">
                  <Properties>
                    <string name="Name">BouncyCube</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>30</X><Y>12</Y><Z>0</Z></CoordinateFrame>
                    <PhysicalProperties name="CustomPhysicalProperties">
                      <Friction>0.4</Friction>
                      <Elasticity>0.75</Elasticity>
                      <Density>1.2</Density>
                    </PhysicalProperties>
                  </Properties>
                </Item>
                <Item class="Part" referent="WELD_CHILD">
                  <Properties>
                    <string name="Name">WeldedFlag</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>1</X><Y>1</Y><Z>1</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>30</X><Y>15</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                  <Item class="WeldConstraint">
                    <Properties>
                      <string name="Name">FlagWeld</string>
                      <Ref name="Part0">BOUNCE_BALL</Ref>
                      <Ref name="Part1">WELD_CHILD</Ref>
                    </Properties>
                  </Item>
                </Item>
                <Item class="Part" referent="MOTOR_BASE">
                  <Properties>
                    <string name="Name">MotorBase</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-20</X><Y>4</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part" referent="MOTOR_ROTOR">
                  <Properties>
                    <string name="Name">MotorRotor</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>6</X><Y>1</Y><Z>1</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-20</X><Y>6</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                  <Item class="HingeConstraint">
                    <Properties>
                      <string name="Name">Spinner</string>
                      <Ref name="Part0">MOTOR_BASE</Ref>
                      <Ref name="Part1">MOTOR_ROTOR</Ref>
                      <string name="ActuatorType">Motor</string>
                      <float name="AngularVelocity">4.0</float>
                    </Properties>
                  </Item>
                </Item>
                <Item class="Part" referent="ROPE_ANCHOR">
                  <Properties>
                    <string name="Name">RopeAnchor</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>1</X><Y>1</Y><Z>1</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-35</X><Y>20</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part" referent="ROPE_BOB">
                  <Properties>
                    <string name="Name">RopeBob</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-35</X><Y>10</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                  <Item class="RopeConstraint">
                    <Properties>
                      <string name="Name">Tether</string>
                      <Ref name="Part0">ROPE_ANCHOR</Ref>
                      <Ref name="Part1">ROPE_BOB</Ref>
                      <float name="Length">6.0</float>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("phys", "Physics Test", ByteArrayInputStream(xml.toByteArray()))
        val ball = place.allParts.first { it.name == "BouncyCube" }
        assertEquals(0.75f, ball.restitution, 0.01f)
        val welded = place.allParts.first { it.name == "WeldedFlag" }
        val rotor = place.allParts.first { it.name == "MotorRotor" }
        val ropeBob = place.allParts.first { it.name == "RopeBob" }
        val ropeAnchor = place.allParts.first { it.name == "RopeAnchor" }

        val physics = PhysicsWorld(place)
        repeat(15) {
            physics.step(0.016f, 0f, 0f, 0f, false, false)
        }
        assertTrue(physics.isSwimming)
        assertEquals("Swimming", physics.getHumanoidState())

        assertTrue(ball.cframe.position.y < 12f)
        assertEquals(ball.cframe.position.y + 3f, welded.cframe.position.y, 0.35f)
        val ropeDist = (ropeBob.cframe.position - ropeAnchor.cframe.position).length()
        assertTrue(ropeDist <= 6.25f)
        assertTrue(rotor.cframe.r11 < 0.99f || kotlin.math.abs(rotor.cframe.r12) > 0.05f)
    }

    @Test
    fun testGraphicsVfxParsingBeamRibbonsAndBytecodeInspector() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part" referent="P0">
                  <Properties>
                    <string name="Name">Pillar</string>
                    <bool name="Anchored">true</bool>
                    <BinaryString name="Tags">Q2xpbWJhYmxlAE5lb24=</BinaryString>
                    <Vector3 name="size"><X>4</X><Y>10</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>5</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                  <Item class="Attachment" referent="A0">
                    <Properties><string name="Name">Att0</string><Vector3 name="Position"><X>0</X><Y>5</Y><Z>0</Z></Vector3></Properties>
                  </Item>
                  <Item class="Attachment" referent="A1">
                    <Properties><string name="Name">Att1</string><Vector3 name="Position"><X>12</X><Y>5</Y><Z>0</Z></Vector3></Properties>
                  </Item>
                  <Item class="SpotLight">
                    <Properties>
                      <string name="Name">ConeLight</string>
                      <float name="Angle">60</float>
                      <token name="Face">5</token>
                      <float name="Range">38</float>
                    </Properties>
                  </Item>
                  <Item class="SurfaceAppearance">
                    <Properties>
                      <string name="Name">PbrMat</string>
                      <Content name="ColorMap"><url>rbxassetid://101</url></Content>
                      <Content name="NormalMap"><url>rbxassetid://102</url></Content>
                      <Content name="RoughnessMap"><url>rbxassetid://103</url></Content>
                      <Content name="MetalnessMap"><url>rbxassetid://104</url></Content>
                    </Properties>
                  </Item>
                  <Item class="Beam">
                    <Properties>
                      <string name="Name">LaserArc</string>
                      <Ref name="Attachment0">A0</Ref>
                      <Ref name="Attachment1">A1</Ref>
                      <float name="CurveSize0">4</float>
                      <float name="Width0">1.5</float>
                    </Properties>
                  </Item>
                  <Item class="Highlight">
                    <Properties>
                      <string name="Name">RimGlow</string>
                      <Color3 name="OutlineColor"><R>0</R><G>1</G><B>1</B></Color3>
                      <float name="FillTransparency">0.7</float>
                    </Properties>
                  </Item>
                </Item>
              </Item>
              <Item class="Lighting">
                <Properties><string name="Name">Lighting</string></Properties>
                <Item class="Sky">
                  <Properties>
                    <string name="Name">DaySky</string>
                    <Content name="SkyboxBk"><url>rbxassetid://201</url></Content>
                    <Content name="SkyboxUp"><url>rbxassetid://202</url></Content>
                  </Properties>
                </Item>
                <Item class="Atmosphere">
                  <Properties>
                    <string name="Name">Atmo</string>
                    <float name="Density">0.42</float>
                    <float name="Haze">2.5</float>
                    <float name="Glare">0.8</float>
                  </Properties>
                </Item>
                <Item class="BlurEffect">
                  <Properties><string name="Name">LensBlur</string><float name="Size">12</float></Properties>
                </Item>
                <Item class="SunRaysEffect">
                  <Properties><string name="Name">Rays</string><float name="Intensity">0.35</float><float name="Spread">0.6</float></Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("vfx", "VFX Test", ByteArrayInputStream(xml.toByteArray()))
        val pillar = place.allParts.first { it.name == "Pillar" }
        assertTrue("Climbable" in pillar.partTags)
        assertTrue("Neon" in pillar.partTags)
        val pbr = pillar.resolveSurfaceAppearance()
        assertNotNull(pbr)
        assertEquals("rbxassetid://102", pbr!!.normalMapId)
        assertEquals("rbxassetid://103", pbr.roughnessMapId)
        assertEquals("rbxassetid://104", pbr.metalnessMapId)
        assertTrue(place.referencedAssetUrls.containsAll(listOf("rbxassetid://101", "rbxassetid://102", "rbxassetid://103", "rbxassetid://104", "rbxassetid://201", "rbxassetid://202")))

        assertEquals(0.42f, place.lighting.atmoDensity, 0.01f)
        assertEquals(2.5f, place.lighting.atmoHaze, 0.01f)
        assertEquals(12f, place.lighting.blurSize, 0.01f)
        assertEquals(0.35f, place.lighting.sunRaysIntensity, 0.01f)
        assertEquals("rbxassetid://201", place.lighting.skyBk)

        assertEquals(1, place.beamsAndTrails.size)
        assertEquals(1, place.highlights.size)

        val beamSys = BeamTrailSystem(place)
        beamSys.step(0.016f)
        val ribbons = beamSys.snapshotRibbons(Vec3(0f, 10f, 30f))
        assertEquals(1, ribbons.size)
        assertTrue(ribbons.first().vertexCount >= 34)

        val bc = byteArrayOf(
            4, 1, 2,
            5, 'p'.code.toByte(), 'r'.code.toByte(), 'i'.code.toByte(), 'n'.code.toByte(), 't'.code.toByte(),
            5, 'h'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte()
        )
        val summary = LuauBytecodeInspector.inspect(bc)
        assertNotNull(summary)
        assertEquals(4, summary!!.version)
        assertEquals(2, summary.stringCount)
        assertEquals(listOf("print", "hello"), summary.sampleStrings)
    }

    @Test
    fun testAnimationsKeyframeSequenceAndMotor6DTransform() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Model" referent="NPC_M">
                  <Properties><string name="Name">NpcRig</string></Properties>
                  <Item class="Humanoid" referent="NPC_H">
                    <Properties><string name="Name">Humanoid</string></Properties>
                    <Item class="Animator" referent="NPC_ANIM">
                      <Properties><string name="Name">Animator</string></Properties>
                    </Item>
                  </Item>
                  <Item class="Part" referent="NPC_TORSO">
                    <Properties>
                      <string name="Name">Torso</string>
                      <bool name="Anchored">true</bool>
                      <Vector3 name="size"><X>2</X><Y>2</Y><Z>1</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>10</X><Y>4</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="Part" referent="NPC_ARM">
                    <Properties>
                      <string name="Name">Right Arm</string>
                      <bool name="Anchored">false</bool>
                      <Vector3 name="size"><X>1</X><Y>2</Y><Z>1</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>11.5</X><Y>4</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="Motor6D">
                    <Properties>
                      <string name="Name">Right Shoulder</string>
                      <Ref name="Part0">NPC_TORSO</Ref>
                      <Ref name="Part1">NPC_ARM</Ref>
                      <CoordinateFrame name="C0"><X>1.5</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="Animation" referent="NPC_ANIM_OBJ">
                    <Properties>
                      <string name="Name">SwingAnim</string>
                      <Content name="AnimationId"><url>rbxassetid://55501</url></Content>
                    </Properties>
                    <Item class="KeyframeSequence">
                      <Properties>
                        <string name="Name">SwingSeq</string>
                        <bool name="Loop">false</bool>
                        <int name="Priority">3</int>
                      </Properties>
                      <Item class="Keyframe">
                        <Properties><string name="Name">Start</string><float name="Time">0</float></Properties>
                        <Item class="Pose">
                          <Properties>
                            <string name="Name">Right Arm</string>
                            <float name="Weight">1</float>
                            <CoordinateFrame name="CFrame"><X>0</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                          </Properties>
                        </Item>
                      </Item>
                      <Item class="Keyframe">
                        <Properties><string name="Name">Strike</string><float name="Time">0.5</float></Properties>
                        <Item class="KeyframeMarker">
                          <Properties><string name="Name">HitEvent</string><string name="Value">SlashNow</string></Properties>
                        </Item>
                        <Item class="Pose">
                          <Properties>
                            <string name="Name">Right Arm</string>
                            <float name="Weight">1</float>
                            <CoordinateFrame name="CFrame"><X>0</X><Y>2</Y><Z>-1</Z></CoordinateFrame>
                          </Properties>
                        </Item>
                      </Item>
                    </Item>
                  </Item>
                </Item>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">AnimDriver</string>
                    <ProtectedString name="Source"><![CDATA[
local Players = game:GetService("Players")
local npc = workspace:FindFirstChild("NpcRig")
local animator = npc.Humanoid.Animator
local track = animator:LoadAnimation(npc.SwingAnim)

local hitFrames = ""
local markerParam = ""
local stoppedFired = false

track.KeyframeReached:Connect(function(kfName)
    hitFrames = hitFrames .. kfName .. ";"
end)
track:GetMarkerReachedSignal("HitEvent"):Connect(function(v)
    markerParam = tostring(v)
end)
track.Stopped:Connect(function()
    stoppedFired = true
end)

track:Play(0, 1, 1)
assert(track.IsPlaying == true and math.abs(track.Length - 0.5) < 0.02, "len")

local localChar = Players.LocalPlayer.Character
local localTrack = localChar.Humanoid:LoadAnimation(npc.SwingAnim)
localTrack.Looped = true
localTrack:Play(0, 1, 1)

task.delay(0.7, function()
    local out = Instance.new("StringValue")
    out.Name = "AnimOut"
    out.Value = hitFrames .. "|" .. markerParam .. "|" .. tostring(stoppedFired)
    out.Parent = workspace
end)
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("anim", "Anim Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()

        repeat(16) {
            runtime.step(0.016f)
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        val npcRig = place.workspace.findFirstChild("NpcRig")!!
        val shoulder = npcRig.findFirstChild("Right Shoulder")!!
        assertTrue("Motor6D.Transform should animate upward on Y", shoulder.motorTransform.position.y > 0.5f)
        assertTrue("PhysicsWorld avatarPoseOverrides should receive animated limb pose", physics.avatarPoseOverrides.containsKey("Right Arm"))

        repeat(36) { runtime.step(0.016f) }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("Strike;|SlashNow|true", place.workspace.findFirstChild("AnimOut")?.valueData)
    }

    @Test
    fun testPhysicsStackingVehicleSeatPlatformStandAndExactShapes() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties>
                    <string name="Name">Floor</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>60</X><Y>2</Y><Z>60</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>-1</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part">
                  <Properties>
                    <string name="Name">StackBottom</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>4</X><Y>2</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-12</X><Y>1.05</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part">
                  <Properties>
                    <string name="Name">StackTop</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-12</X><Y>3.1</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="VehicleSeat" referent="VS_0">
                  <Properties>
                    <string name="Name">KartSeat</string>
                    <bool name="Anchored">false</bool>
                    <float name="ThrottleFloat">1</float>
                    <float name="MaxSpeed">30</float>
                    <Vector3 name="size"><X>2</X><Y>1</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>1.5</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part" referent="CHASSIS_0">
                  <Properties>
                    <string name="Name">KartChassis</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>4</X><Y>1</Y><Z>6</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>0.5</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="WeldConstraint">
                  <Properties>
                    <string name="Name">ChassisWeld</string>
                    <Ref name="Part0">VS_0</Ref>
                    <Ref name="Part1">CHASSIS_0</Ref>
                  </Properties>
                </Item>
                <Item class="Part">
                  <Properties>
                    <string name="Name">UnitBall</string>
                    <bool name="Anchored">true</bool>
                    <token name="shape">0</token>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>20</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="WedgePart">
                  <Properties>
                    <string name="Name">RampWedge</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>30</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part">
                  <Properties>
                    <string name="Name">RollCyl</string>
                    <bool name="Anchored">true</bool>
                    <token name="shape">2</token>
                    <Vector3 name="size"><X>6</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>40</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">PhysicsShapesTest</string>
                    <ProtectedString name="Source"><![CDATA[
local Players = game:GetService("Players")

local ballHit = workspace:Raycast(Vector3.new(20, 10, 0), Vector3.new(0, -20, 0))
local ballCornerMiss = workspace:Raycast(Vector3.new(21.9, 10, 1.9), Vector3.new(0, -20, 0))
assert(ballHit ~= nil and ballHit.Instance.Name == "UnitBall", "ballHit")
assert(ballCornerMiss == nil or ballCornerMiss.Instance.Name == "Floor", "ballCornerMiss should miss sphere corner")

local wedgeHit = workspace:Raycast(Vector3.new(30, 10, 0), Vector3.new(0, -20, 0))
local wedgeMiss = workspace:Raycast(Vector3.new(27, 3.5, -1.5), Vector3.new(8, 0, 0))
assert(wedgeHit ~= nil and wedgeHit.Instance.Name == "RampWedge" and wedgeHit.Normal.Y > 0.5 and wedgeHit.Normal.Z < -0.5, "wedgeSlope")
assert(wedgeMiss == nil, "wedge empty upper-front should miss wedge")

local cylHit = workspace:Raycast(Vector3.new(40, 10, 0), Vector3.new(0, -20, 0))
local cylCornerMiss = workspace:Raycast(Vector3.new(35, 3.6, 1.6), Vector3.new(10, 0, 0))
assert(cylHit ~= nil and cylHit.Instance.Name == "RollCyl", "cylHit")
assert(cylCornerMiss == nil, "cylCornerMiss")

local probe = Instance.new("Part")
probe.Name = "Probe"
probe.Anchored = true
probe.Size = Vector3.new(0.4, 0.4, 0.4)
probe.CFrame = CFrame.new(21.8, 2, 1.8)
probe.Parent = workspace
local cornerHits = workspace:GetPartsInPart(probe)
local foundBallInCorner = false
for _, p in ipairs(cornerHits) do
    if p.Name == "UnitBall" then foundBallInCorner = true end
end
assert(foundBallInCorner == false, "GetPartsInPart should respect exact sphere shape")

local hum = Players.LocalPlayer.Character.Humanoid
hum.PlatformStand = true
assert(hum:GetState() == "PlatformStanding", "platformStand state")

local out = Instance.new("StringValue")
out.Name = "ShapePhysicsOut"
out.Value = "OK"
out.Parent = workspace
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("phys4", "Physics Shapes", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()

        val seat = place.workspace.findFirstChild("KartSeat")!!
        val chassis = place.workspace.findFirstChild("KartChassis")!!
        val startSeatZ = seat.cframe.position.z
        val startChassisZ = chassis.cframe.position.z
        physics.teleportAvatarTo(seat.cframe.position + Vec3(0f, 1.2f, 0f))

        repeat(45) {
            runtime.step(0.016f)
            physics.step(0.016f, 0f, 1f, 0f, jumpRequested = false, isFreeCam = false)
        }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("OK", place.workspace.findFirstChild("ShapePhysicsOut")?.valueData)

        val stackBottom = place.workspace.findFirstChild("StackBottom")!!
        val stackTop = place.workspace.findFirstChild("StackTop")!!
        assertTrue("StackBottom should rest cleanly on floor (Y ~ 1.0)", stackBottom.cframe.position.y in 0.85f..1.25f)
        assertTrue("StackTop should stay stacked on StackBottom without tunneling (Y ~ 3.0)", stackTop.cframe.position.y > 2.65f)

        assertTrue("VehicleSeat should drive forward (-Z)", seat.cframe.position.z < startSeatZ - 2f)
        assertTrue("Welded chassis should move with VehicleSeat", chassis.cframe.position.z < startChassisZ - 2f)
    }

    @Test
    fun testSpatialHashPhysicsScale2500Parts() {
        val sb = StringBuilder()
        sb.append("<roblox version=\"4\"><Item class=\"Workspace\"><Properties><string name=\"Name\">Workspace</string></Properties>")
        sb.append("""
            <Item class="Part"><Properties>
                <string name="Name">MainFloor</string>
                <bool name="Anchored">true</bool>
                <Vector3 name="size"><X>200</X><Y>4</Y><Z>200</Z></Vector3>
                <CoordinateFrame name="CFrame"><X>0</X><Y>-2</Y><Z>0</Z></CoordinateFrame>
            </Properties></Item>
        """.trimIndent())
        for (i in 0 until 2550) {
            val gx = (i % 50) * 8 - 200
            val gz = (i / 50) * 8 - 200
            sb.append(
                "<Item class=\"Part\"><Properties><string name=\"Name\">P$i</string>" +
                    "<bool name=\"Anchored\">true</bool>" +
                    "<Vector3 name=\"size\"><X>2</X><Y>2</Y><Z>2</Z></Vector3>" +
                    "<CoordinateFrame name=\"CFrame\"><X>$gx</X><Y>1</Y><Z>$gz</Z></CoordinateFrame>" +
                    "</Properties></Item>"
            )
        }
        sb.append("""
            <Item class="Part"><Properties>
                <string name="Name">HighPad</string>
                <bool name="Anchored">true</bool>
                <Vector3 name="size"><X>10</X><Y>2</Y><Z>10</Z></Vector3>
                <CoordinateFrame name="CFrame"><X>0</X><Y>9</Y><Z>0</Z></CoordinateFrame>
            </Properties></Item>
        """.trimIndent())
        for (d in 0 until 10) {
            sb.append(
                "<Item class=\"Part\"><Properties><string name=\"Name\">Dyn$d</string>" +
                    "<bool name=\"Anchored\">false</bool>" +
                    "<Vector3 name=\"size\"><X>2</X><Y>2</Y><Z>2</Z></Vector3>" +
                    "<CoordinateFrame name=\"CFrame\"><X>${d * 5}</X><Y>12</Y><Z>10</Z></CoordinateFrame>" +
                    "</Properties></Item>"
            )
        }
        sb.append("</Item></roblox>")

        val place = RbxPlaceLoader.load("scale2500", "Scale 2500", ByteArrayInputStream(sb.toString().toByteArray()))
        assertTrue(place.allParts.size > 2550)
        val physics = PhysicsWorld(place)
        physics.teleportAvatarTo(Vec3(0f, 15f, 0f))
        repeat(45) {
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue("Avatar should rest above HighPad (Y >= 10), was ${physics.avatarPos.y}", physics.avatarPos.y >= 10.0f)
        val dyn0 = place.workspace.findFirstChild("Dyn0")!!
        assertTrue("Dynamic part Dyn0 should settle cleanly on MainFloor", dyn0.cframe.position.y in 0.8f..12.0f)
    }

    @Test
    fun testExtendedPhysicsConstraintsRigidBodyTorqueAndCollisionGroups() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part" referent="FLOOR">
                  <Properties>
                    <string name="Name">Floor</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>100</X><Y>2</Y><Z>100</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>-1</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part" referent="GHOST_PAD">
                  <Properties>
                    <string name="Name">GhostPad</string>
                    <bool name="Anchored">true</bool>
                    <string name="CollisionGroup">Ghosts</string>
                    <Vector3 name="size"><X>12</X><Y>2</Y><Z>12</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>4</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part" referent="SPINNER">
                  <Properties>
                    <string name="Name">TorqueBox</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>20</X><Y>10</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                  <Item class="Torque">
                    <Properties>
                      <string name="Name">SpinTorque</string>
                      <Vector3 name="Torque"><X>0</X><Y>180</Y><Z>0</Z></Vector3>
                    </Properties>
                  </Item>
                </Item>
                <Item class="Part" referent="ANCHOR">
                  <Properties>
                    <string name="Name">Anchor</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-20</X><Y>15</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                  <Item class="Attachment" referent="A0">
                    <Properties><string name="Name">A0</string><Vector3 name="Position"><X>4</X><Y>0</Y><Z>0</Z></Vector3></Properties>
                  </Item>
                </Item>
                <Item class="Part" referent="BOB">
                  <Properties>
                    <string name="Name">SocketBob</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>-10</X><Y>15</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                  <Item class="Attachment" referent="A1">
                    <Properties><string name="Name">A1</string><Vector3 name="Position"><X>0</X><Y>0</Y><Z>0</Z></Vector3></Properties>
                  </Item>
                  <Item class="BallSocketConstraint">
                    <Properties>
                      <string name="Name">BallJoint</string>
                      <Ref name="Attachment0">A0</Ref>
                      <Ref name="Attachment1">A1</Ref>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("rigid", "Rigid Constraints", ByteArrayInputStream(xml.toByteArray()))
        place.setCollisionGroupsCollidable("Default", "Ghosts", false)
        val physics = PhysicsWorld(place)
        repeat(20) { physics.step(0.016f, 0f, 0f, 0f, false, false) }

        val spinner = place.workspace.findFirstChild("TorqueBox")!!
        val bob = place.workspace.findFirstChild("SocketBob")!!
        val anchor = place.workspace.findFirstChild("Anchor")!!

        assertTrue("Expected positive Y rotVelocity, got ${spinner.rotVelocity}", spinner.rotVelocity.y > 0.2f)
        assertTrue("Avatar should pass through GhostPad cleanly, y=${physics.avatarPos.y}", physics.avatarPos.y < 4.5f)
        val dist = (bob.cframe.position - anchor.cframe.position).length()
        assertTrue("Expected BallSocketConstraint to pull parts to pivot dist 4.0, dist=$dist", dist in 3.8f..4.2f)
    }
}
