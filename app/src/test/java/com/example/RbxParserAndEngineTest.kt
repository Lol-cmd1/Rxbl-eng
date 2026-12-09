package com.example

import com.example.rbx.engine.LuauBytecodeVm
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.Math3D
import com.example.rbx.engine.ParticleSystem
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.BrickColors
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.NormalId
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DracoAndCsgDecoder
import com.example.rbx.parser.Lz4BlockDecoder
import com.example.rbx.parser.RbxPlaceLoader
import com.example.rbx.parser.RbxlBinaryParser
import com.example.rbx.parser.RobloxMeshDecoder
import com.example.rbx.ui.parseRobloxRichText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class RbxParserAndEngineTest {

    @Test
    fun testXmlRbxlxPlaceLoadAndRayPicking() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="SpawnLocation">
                  <Properties>
                    <string name="Name">StartPad</string>
                    <bool name="Anchored">true</bool>
                    <int name="BrickColor">23</int>
                    <token name="Material">272</token>
                    <Vector3 name="size"><X>12</X><Y>2</Y><Z>12</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>1</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part">
                  <Properties>
                    <string name="Name">NeonBlock</string>
                    <bool name="Anchored">true</bool>
                    <token name="Material">288</token>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>10</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
              <Item class="Lighting">
                <Properties><float name="ClockTime">15.5</float></Properties>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("test", "Test Place", ByteArrayInputStream(xml.toByteArray()))
        assertEquals("RBXLX", place.format)
        assertEquals(2, place.allParts.size)
        assertEquals(1, place.spawnLocations.size)
        assertEquals(15.5f, place.lighting.clockTime, 0.01f)

        val neon = place.allParts.first { it.name == "NeonBlock" }
        assertEquals(RbxMaterial.Neon, neon.material)

        val ray = Math3D.Ray(Vec3(10f, 2f, 20f), Vec3(0f, 0f, -1f))
        val hitDist = Math3D.rayIntersectsObb(ray, neon.cframe, neon.size)
        assertNotNull(hitDist)
        assertEquals(18f, hitDist!!, 0.01f)

        val physics = PhysicsWorld(place)
        assertTrue(physics.avatarPos.y > 2f)
    }

    @Test
    fun testXmlMeshPartContentUrlAndDecal() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="MeshPart">
                  <Properties>
                    <string name="Name">CustomCrate</string>
                    <Content name="MeshId"><url>rbxassetid://12345678</url></Content>
                    <Content name="TextureID"><url>rbxassetid://87654321</url></Content>
                    <Vector3 name="InitialSize"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("mesh", "Mesh Test", ByteArrayInputStream(xml.toByteArray()))
        val crate = place.allParts.first()
        assertEquals("url:rbxassetid://12345678", crate.resolveEffectiveMeshKey())
        assertEquals("rbxassetid://87654321", crate.resolveEffectiveTextureId())
        assertTrue(place.referencedAssetUrls.contains("rbxassetid://12345678"))
        assertTrue(place.referencedAssetUrls.contains("rbxassetid://87654321"))
    }

    @Test
    fun testFileMeshV1AndV2Decode() {
        // FileMesh v1.01 ASCII triangle
        val v1 = """
            version 1.01
            1
            [0,0,0][0,1,0][0,0,0][1,0,0][0,1,0][1,0,0][0,0,1][0,1,0][0,1,0]
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val meshV1 = RobloxMeshDecoder.decodeFileMesh(v1)
        assertNotNull(meshV1)
        assertEquals(3, meshV1!!.indices.size)
        assertEquals(27, meshV1.vertices.size)

        // FileMesh v2.00 binary triangle (36-byte vertex, 12-byte face)
        val out = ByteArrayOutputStream()
        out.write("version 2.00\n".toByteArray(StandardCharsets.US_ASCII))
        val hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(12) // sizeof header
        hdr.put(36)      // vertSize (pos3+norm3+uv2+rgba4 = 36)
        hdr.put(12)      // faceSize
        hdr.putInt(3)    // numVerts
        hdr.putInt(1)    // numFaces
        out.write(hdr.array())

        val body = ByteBuffer.allocate(3 * 36 + 12).order(ByteOrder.LITTLE_ENDIAN)
        val coords = listOf(0f to 0f, 1f to 0f, 0f to 1f)
        for ((x, z) in coords) {
            body.putFloat(x); body.putFloat(0f); body.putFloat(z) // pos
            body.putFloat(0f); body.putFloat(1f); body.putFloat(0f) // normal
            body.putFloat(x); body.putFloat(z) // uv
            body.putInt(0xFFFFFFFF.toInt()) // rgba
        }
        body.putInt(0); body.putInt(1); body.putInt(2)
        out.write(body.array())

        val meshV2 = RobloxMeshDecoder.decodeFileMesh(out.toByteArray())
        assertNotNull(meshV2)
        assertEquals(3, meshV2!!.indices.size)
        assertEquals(1f, meshV2.boundsMax.x, 0.001f)
    }

    @Test
    fun testUnionCsgmdlXorDecode() {
        val xorKey = intArrayOf(
            86, 46, 110, 88, 49, 32, 48, 4, 52, 105, 12, 119, 12, 1, 94, 0,
            26, 96, 55, 105, 29, 82, 43, 7, 79, 36, 89, 101, 83, 4, 122
        )
        val buf = ByteBuffer.allocate(6 + 4 + 16 + 8 + 3 * 36 + 4 + 12).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("CSGMDL".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(2) // version 2
        buf.put(ByteArray(16)) // 16-byte hash
        buf.putInt(3) // vCount
        buf.putInt(36) // vStride
        for (i in 0 until 3) {
            buf.putFloat(i.toFloat()); buf.putFloat(0f); buf.putFloat(0f)
            buf.putFloat(0f); buf.putFloat(1f); buf.putFloat(0f)
            buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(0f)
        }
        buf.putInt(3)
        buf.putInt(0); buf.putInt(1); buf.putInt(2)

        val clear = buf.array()
        val masked = ByteArray(clear.size) { i -> (clear[i].toInt() xor xorKey[i % xorKey.size]).toByte() }

        val decoded = RobloxMeshDecoder.decodeUnionMeshData(masked)
        assertNotNull(decoded)
        assertEquals(3, decoded!!.indices.size)
        assertEquals(2f, decoded.boundsMax.x, 0.001f)
    }

    @Test
    fun testLuauLeaderstatsExecution() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">LeaderstatsScript</string>
                    <ProtectedString name="Source">
local Players = game:GetService("Players")
Players.PlayerAdded:Connect(function(player)
  local ls = Instance.new("Folder")
  ls.Name = "leaderstats"
  ls.Parent = player
  local stage = Instance.new("IntValue")
  stage.Name = "Stage"
  stage.Value = 3
  stage.Parent = ls
end)
                    </ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("ls", "Leaderstats", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        var captured: Map<String, String> = emptyMap()
        val runtime = LuauRuntime(place, physics, { _, _, _ -> }, { stats -> captured = stats })
        runtime.startAllScripts()
        assertEquals("3", captured["Stage"])
        runtime.stop()
    }

    @Test
    fun testBinaryRbxlHeaderAndUncompressedChunk() {
        val out = ByteArrayOutputStream()
        // 14-byte standard Roblox binary magic
        out.write(
            byteArrayOf(
                0x3C, 0x72, 0x6F, 0x62, 0x6C, 0x6F, 0x78, 0x21,
                0x89.toByte(), 0xFF.toByte(), 0x0D, 0x0A, 0x1A, 0x0A
            )
        )
        val hdr = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(0) // version
        hdr.putInt(1)   // classCount
        hdr.putInt(1)   // instanceCount
        hdr.putLong(0)  // reserved
        out.write(hdr.array())

        // INST chunk (uncompressed) for 1 Workspace instance (referent 0)
        val instPayload = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        instPayload.putInt(0) // classIndex
        val clsBytes = "Workspace".toByteArray(StandardCharsets.UTF_8)
        instPayload.putInt(clsBytes.size)
        instPayload.put(clsBytes)
        instPayload.put(1) // service format
        instPayload.putInt(1) // count
        instPayload.putInt(0) // interleaved ref 0
        instPayload.put(1) // service marker
        val instBytes = instPayload.array().copyOf(instPayload.position())

        writeChunk(out, "INST", instBytes)
        writeChunk(out, "END\u0000", ByteArray(0))

        val bytes = out.toByteArray()
        assertTrue(RbxlBinaryParser.isBinaryRbxl(bytes))
        val parsed = RbxlBinaryParser.parse(bytes)
        assertEquals("Workspace", parsed.root.children.first().className)
    }

    @Test
    fun testLz4DecompressLiteralOnly() {
        // Token 0x50 = 5 literal bytes, 0 match
        val compressed = byteArrayOf(0x50, 'H'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte())
        val result = Lz4BlockDecoder.decompress(compressed, 5)
        assertEquals("Hello", String(result, StandardCharsets.UTF_8))
    }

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
    fun testXmlGuiUDim2Vector2AndBillboardAdornee() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part" referent="PART_GOAL">
                  <Properties>
                    <string name="Name">GoalPart</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>5</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterPlayer">
                <Properties>
                  <string name="Name">StarterPlayer</string>
                  <token name="GameAvatarType">1</token>
                </Properties>
              </Item>
              <Item class="SoundService">
                <Properties><string name="Name">SoundService</string></Properties>
                <Item class="Sound">
                  <Properties>
                    <string name="Name">ThemeMusic</string>
                    <Content name="SoundId"><url>rbxassetid://1843536100</url></Content>
                    <float name="Volume">0.75</float>
                    <bool name="Looped">true</bool>
                    <bool name="Playing">true</bool>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterGui">
                <Properties><string name="Name">StarterGui</string></Properties>
                <Item class="ScreenGui">
                  <Properties><string name="Name">MainHud</string></Properties>
                  <Item class="TextButton">
                    <Properties>
                      <string name="Name">ActionBtn</string>
                      <string name="Text">Tap Me</string>
                      <UDim2 name="Position"><X><S>0.5</S><O>-20</O></X><Y><S>0.8</S><O>10</O></Y></UDim2>
                      <UDim2 name="Size"><XS>0</XS><XO>160</XO><YS>0</YS><YO>48</YO></UDim2>
                      <Vector2 name="AnchorPoint"><X>0.5</X><Y>1</Y></Vector2>
                    </Properties>
                  </Item>
                </Item>
                <Item class="BillboardGui">
                  <Properties>
                    <string name="Name">GoalTag</string>
                    <Ref name="Adornee">PART_GOAL</Ref>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("gui", "GUI Test", ByteArrayInputStream(xml.toByteArray()))
        assertEquals(AvatarRigType.R15, place.avatarRigType)
        assertEquals(1, place.sounds.size)
        assertEquals("rbxassetid://1843536100", place.sounds.first().soundId)
        assertTrue(place.referencedAssetUrls.contains("rbxassetid://1843536100"))

        val sg = requireNotNull(place.starterGui)
        val btn = requireNotNull(sg.findFirstChild("ActionBtn", true))
        assertEquals(UDim2(0.5f, -20, 0.8f, 10), btn.guiPosition)
        assertEquals(UDim2(0f, 160, 0f, 48), btn.guiSize)
        assertEquals(0.5f, btn.anchorPoint.x, 0.001f)
        assertEquals(1.0f, btn.anchorPoint.y, 0.001f)

        val bb = requireNotNull(sg.findFirstChild("GoalTag"))
        assertEquals("GoalPart", bb.adornee?.name)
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
    fun testStarterGuiCloneToPlayerGuiAndButtonClick() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties></Item>
              <Item class="StarterGui">
                <Properties><string name="Name">StarterGui</string></Properties>
                <Item class="ScreenGui">
                  <Properties><string name="Name">Hud</string></Properties>
                  <Item class="TextButton">
                    <Properties>
                      <string name="Name">ClickBtn</string>
                      <string name="Text">Before</string>
                    </Properties>
                    <Item class="LocalScript">
                      <Properties>
                        <string name="Name">BtnScript</string>
                        <ProtectedString name="Source">
local b = script.Parent
b.MouseButton1Click:Connect(function()
  b.Text = "After"
end)
                        </ProtectedString>
                      </Properties>
                    </Item>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("pg", "PlayerGui Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val runtime = LuauRuntime(place, physics, { _, _, _ -> })
        runtime.startAllScripts()

        val clonedBtn = runtime.playerGui.findFirstChild("ClickBtn", true)
        assertNotNull(clonedBtn)
        assertEquals("Before", clonedBtn!!.labelText)

        runtime.fireGuiButtonClick(clonedBtn.id)
        assertEquals("After", clonedBtn.labelText)
        assertEquals("Before", place.starterGui?.findFirstChild("ClickBtn", true)?.labelText)
        runtime.stop()
    }

    @Test
    fun testLuauModuleScriptMetatableTweenRaycastAndRemotes() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties>
                    <string name="Name">TargetBox</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>6</X><Y>6</Y><Z>6</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">MainScript</string>
                    <ProtectedString name="Source">
local Rep = game:GetService("ReplicatedStorage")
local TweenService = game:GetService("TweenService")
local Mod = require(Rep:FindFirstChild("CounterClass"))
local remote = Rep:FindFirstChild("PingEvent")

local obj = Mod.new(10)
obj:Add(5)

local part = workspace:FindFirstChild("TargetBox")
local tween = TweenService:Create(part, TweenInfo.new(1, Enum.EasingStyle.Linear, Enum.EasingDirection.Out), {Transparency = 0.8})
tween:Play()

local res = workspace:Raycast(Vector3.new(0, 0, 20), Vector3.new(0, 0, -40))
local baseVal = obj.Count
if res and res.Instance == part then
  baseVal = baseVal + 100
end

remote.OnServerEvent:Connect(function(plr, bonus)
  obj:Add(bonus)
  local ls = plr:FindFirstChild("leaderstats")
  if ls then
    local val = ls:FindFirstChild("Result")
    if val then
      val.Value = baseVal + bonus
    end
  end
end)
                    </ProtectedString>
                  </Properties>
                </Item>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">ClientPingScript</string>
                    <ProtectedString name="Source">
local Rep = game:GetService("ReplicatedStorage")
local remote = Rep:FindFirstChild("PingEvent")
local ls = Instance.new("Folder")
ls.Name = "leaderstats"
ls.Parent = game:GetService("Players").LocalPlayer
local val = Instance.new("IntValue")
val.Name = "Result"
val.Value = 0
val.Parent = ls
remote:FireServer(7)
                    </ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="ReplicatedStorage">
                <Properties><string name="Name">ReplicatedStorage</string></Properties>
                <Item class="ModuleScript">
                  <Properties>
                    <string name="Name">CounterClass</string>
                    <ProtectedString name="Source">
local Counter = {}
Counter.__index = Counter
function Counter.new(startVal)
  local self = setmetatable({}, Counter)
  self.Count = startVal
  return self
end
function Counter:Add(delta)
  self.Count = self.Count + delta
end
return Counter
                    </ProtectedString>
                  </Properties>
                </Item>
                <Item class="RemoteEvent">
                  <Properties><string name="Name">PingEvent</string></Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("luau_adv", "Advanced Luau", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        var captured: Map<String, String> = emptyMap()
        val runtime = LuauRuntime(place, physics, { _, _, _ -> }, { stats -> captured = stats })
        runtime.startAllScripts()
        runtime.step(0.016f)
        assertEquals("122", captured["Result"])

        runtime.step(0.484f)
        val box = place.allParts.first { it.name == "TargetBox" }
        assertEquals(0.4f, box.transparency, 0.05f)
        runtime.stop()
    }

    @Test
    fun testStarterPackToolProximityPromptClickDetectorParticlesAndPostFx() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties>
                    <string name="Name">Console</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>2</Y><Z>-5</Z></CoordinateFrame>
                  </Properties>
                  <Item class="ProximityPrompt">
                    <Properties>
                      <string name="Name">UsePrompt</string>
                      <string name="ActionText">Activate</string>
                      <float name="HoldDuration">0.25</float>
                    </Properties>
                  </Item>
                  <Item class="ClickDetector">
                    <Properties>
                      <string name="Name">ClickConsole</string>
                      <float name="MaxActivationDistance">28</float>
                    </Properties>
                  </Item>
                  <Item class="ParticleEmitter">
                    <Properties>
                      <string name="Name">BurstFx</string>
                      <bool name="Enabled">false</bool>
                      <float name="Rate">0</float>
                      <NumberRange name="Speed">3 7</NumberRange>
                      <NumberRange name="Lifetime">1 2</NumberRange>
                      <NumberSequence name="Size">0 0.8 0</NumberSequence>
                      <ColorSequence name="Color">0 0.2 0.8 1 0</ColorSequence>
                    </Properties>
                  </Item>
                  <Item class="SurfaceGui">
                    <Properties>
                      <string name="Name">ScreenPanel</string>
                      <token name="Face">2</token>
                    </Properties>
                  </Item>
                </Item>
              </Item>
              <Item class="Lighting">
                <Properties><string name="Name">Lighting</string></Properties>
                <Item class="ColorCorrectionEffect">
                  <Properties>
                    <string name="Name">Grade</string>
                    <float name="Saturation">0.25</float>
                    <float name="Contrast">0.15</float>
                    <Color3 name="TintColor"><R>0.9</R><G>1.0</G><B>1.0</B></Color3>
                  </Properties>
                </Item>
                <Item class="BloomEffect">
                  <Properties>
                    <string name="Name">Glow</string>
                    <float name="Intensity">0.6</float>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterPack">
                <Properties><string name="Name">StarterPack</string></Properties>
                <Item class="Tool">
                  <Properties>
                    <string name="Name">SparkSword</string>
                    <string name="ToolTip">Emit sparks</string>
                  </Properties>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">Handle</string>
                      <Vector3 name="size"><X>1</X><Y>1</Y><Z>3</Z></Vector3>
                    </Properties>
                  </Item>
                  <Item class="LocalScript">
                    <Properties>
                      <string name="Name">SwordClient</string>
                      <ProtectedString name="Source">
local tool = script.Parent
tool.Activated:Connect(function()
  print("Activated tool!")
end)
                      </ProtectedString>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("sys", "Systems Test", ByteArrayInputStream(xml.toByteArray()))
        assertNotNull(place.starterPack)
        assertEquals(1, place.proximityPrompts.size)
        assertEquals(1, place.particleEmitters.size)
        assertEquals(0.25f, place.lighting.saturation, 0.01f)
        assertEquals(0.6f, place.lighting.bloomIntensity, 0.01f)
        val sg = place.workspace.findFirstChild("ScreenPanel", true)
        assertEquals(NormalId.Back, sg?.surfaceFace)

        val physics = PhysicsWorld(place)
        val particles = ParticleSystem(place)
        val logs = mutableListOf<String>()
        val runtime = LuauRuntime(
            place = place,
            physics = physics,
            onConsoleLog = { _, _, msg -> logs.add(msg) },
            onEmitParticles = { emitter, n -> particles.emitBurst(emitter, n) }
        )
        runtime.startAllScripts()
        assertEquals(1, runtime.ownedTools.size)
        val tool = runtime.ownedTools.first()
        runtime.equipOrToggleTool(tool.id)
        assertEquals(7, physics.buildAvatarLimbs().size) // 6 R6 limbs + 1 equipped Tool Handle
        runtime.activateEquippedTool()
        assertTrue(logs.contains("Activated tool!"))

        particles.emitBurst(place.particleEmitters.first(), 10)
        particles.step(0.05f)
        assertEquals(10, particles.snapshotRenders().size)
        runtime.stop()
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
        // Avatar spawned at (0, 4+, 0) inside the 20x8x20 Pool -> should enter Swimming state
        repeat(15) {
            physics.step(0.016f, 0f, 0f, 0f, false, false)
        }
        assertTrue(physics.isSwimming)
        assertEquals("Swimming", physics.getHumanoidState())

        // Ball dropped under gravity and stays welded +3 above ball; rope bob clamped within length 6; motor rotor rotates
        assertTrue(ball.cframe.position.y < 12f)
        assertEquals(ball.cframe.position.y + 3f, welded.cframe.position.y, 0.35f)
        val ropeDist = (ropeBob.cframe.position - ropeAnchor.cframe.position).length()
        assertTrue(ropeDist <= 6.25f)
        assertTrue(rotor.cframe.r11 < 0.99f || kotlin.math.abs(rotor.cframe.r12) > 0.05f)
    }

    @Test
    fun testLuauCoroutinesBit32Utf8PatternsRepeatUntilAndServices() {
        val tempDir = java.nio.file.Files.createTempDirectory("bloxforge_ds_test").toFile()
        try {
            val xml = """
                <roblox version="4">
                  <Item class="Workspace">
                    <Properties><string name="Name">Workspace</string></Properties>
                    <Item class="Part">
                      <Properties>
                        <string name="Name">TaggedCrate</string>
                        <bool name="Anchored">true</bool>
                        <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                        <CoordinateFrame name="CFrame"><X>10</X><Y>2</Y><Z>10</Z></CoordinateFrame>
                      </Properties>
                    </Item>
                    <Item class="Part">
                      <Properties>
                        <string name="Name">DisposableBox</string>
                        <bool name="Anchored">true</bool>
                        <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                        <CoordinateFrame name="CFrame"><X>-10</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                      </Properties>
                    </Item>
                    <Item class="LocalScript">
                      <Properties>
                        <string name="Name">FeatureScript</string>
                        <ProtectedString name="Source">
local CollectionService = game:GetService("CollectionService")
local Debris = game:GetService("Debris")
local ContextActionService = game:GetService("ContextActionService")
local PathfindingService = game:GetService("PathfindingService")
local DataStoreService = game:GetService("DataStoreService")
local MarketplaceService = game:GetService("MarketplaceService")
local Players = game:GetService("Players")

local ls = Instance.new("Folder")
ls.Name = "leaderstats"
ls.Parent = Players.LocalPlayer

local function setStat(k, v)
  local sv = Instance.new("StringValue")
  sv.Name = k
  sv.Value = tostring(v)
  sv.Parent = ls
end

-- 1. Coroutine ping-pong + wrap
local co = coroutine.create(function(a)
  local b = coroutine.yield(a + 10)
  return b * 2
end)
local ok1, r1 = coroutine.resume(co, 5)
local st1 = coroutine.status(co)
local ok2, r2 = coroutine.resume(co, 7)
local w = coroutine.wrap(function(x) return x + 3 end)
setStat("Co", tostring(ok1) .. ":" .. tostring(r1) .. ":" .. st1 .. ":" .. tostring(r2) .. ":" .. tostring(w(4)))

-- 2. bit32 and utf8
local bw = bit32.bxor(bit32.band(0xF0, 0x3C), bit32.lshift(1, 2))
local ulen = utf8.len("Hi🚀")
setStat("BitUtf", tostring(bw) .. ":" .. tostring(ulen))

-- 3. Lua patterns + repeat..until
local s1, e1, key, num = string.find("score=42!", "(%a+)=(%d+)")
local subbed, cnt = string.gsub("a1 b22", "(%a)(%d+)", function(ch, n) return ch .. ":" .. tostring(tonumber(n) * 2) end)
local sum = 0
local idx = 1
repeat
  sum = sum + idx
  idx = idx + 1
until idx > 4
setStat("Pat", key .. "/" .. num .. "/" .. subbed .. "/" .. tostring(sum))

-- 4. CFrame.fromAxisAngle + Inverse
local rot = CFrame.fromAxisAngle(Vector3.new(0, 1, 0), math.pi * 0.5)
local ident = rot * rot:Inverse()
setStat("CfInv", tostring(math.floor(ident.Position.Magnitude + 0.5)))

-- 5. CollectionService + Debris
local crate = workspace:FindFirstChild("TaggedCrate")
CollectionService:AddTag(crate, "Collectible")
local tagged = CollectionService:GetTagged("Collectible")
setStat("TagCnt", tostring(#tagged) .. ":" .. tostring(CollectionService:HasTag(crate, "Collectible")))
local tempBox = workspace:FindFirstChild("DisposableBox")
Debris:AddItem(tempBox, 0.25)

-- 6. PathfindingService A*
local path = PathfindingService:CreatePath({AgentRadius = 2})
path:ComputeAsync(Vector3.new(0, 4, 0), Vector3.new(18, 4, 18))
local wps = path:GetWaypoints()
setStat("Path", path.Status .. ":" .. tostring(#wps >= 2))

-- 7. DataStoreService + MarketplaceService + ContextActionService
local ds = DataStoreService:GetDataStore("TestStore")
ds:SetAsync("Coins", 50)
local afterInc = ds:IncrementAsync("Coins", 25)
setStat("Coins", tostring(afterInc))

MarketplaceService:PromptGamePassPurchase(Players.LocalPlayer, 999)
setStat("Pass", tostring(MarketplaceService:UserOwnsGamePassAsync(Players.LocalPlayer, 999)))

local actionCount = 0
ContextActionService:BindAction("DashAction", function()
  actionCount = actionCount + 1
  local cStat = ls:FindFirstChild("DashCalls")
  if not cStat then
    cStat = Instance.new("IntValue")
    cStat.Name = "DashCalls"
    cStat.Parent = ls
  end
  cStat.Value = actionCount
end, true)
                        </ProtectedString>
                      </Properties>
                    </Item>
                  </Item>
                </roblox>
            """.trimIndent()

            val place = RbxPlaceLoader.load("luau_full", "Full Luau", ByteArrayInputStream(xml.toByteArray()))
            val physics = PhysicsWorld(place)
            var stats: Map<String, String> = emptyMap()
            var actionsChanged = 0
            val runtime = LuauRuntime(
                place = place,
                physics = physics,
                onConsoleLog = { lvl, src, msg ->
                    if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) {
                        throw AssertionError("Luau error in $src: $msg")
                    }
                },
                onLeaderstatsChanged = { stats = it },
                dataStoreDir = tempDir,
                onContextActionsChanged = { actionsChanged++ }
            )
            runtime.startAllScripts()

            assertEquals("true:15:suspended:14:7", stats["Co"])
            assertEquals("52:3", stats["BitUtf"])
            assertEquals("score/42/a:2 b:44/10", stats["Pat"])
            assertEquals("0", stats["CfInv"])
            assertEquals("1:true", stats["TagCnt"])
            assertEquals("Success:true", stats["Path"])
            assertEquals("75", stats["Coins"])
            assertEquals("true", stats["Pass"])
            assertTrue(actionsChanged >= 1)
            assertEquals(1, runtime.boundContextActions.values.count { it.createTouchButton })

            runtime.fireContextAction("DashAction")
            assertEquals("1", stats["DashCalls"])

            // Debris removes DisposableBox after 0.25s
            assertNotNull(place.workspace.findFirstChild("DisposableBox"))
            runtime.step(0.35f)
            assertEquals(null, place.workspace.findFirstChild("DisposableBox"))
            runtime.stop()

            // Verify DataStore persistence across a brand new LuauRuntime pointing at tempDir
            val dsCheckPlace = RbxPlaceLoader.load(
                "ds2",
                "DS2",
                ByteArrayInputStream(
                    """
                    <roblox version="4">
                      <Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties>
                        <Item class="LocalScript"><Properties><string name="Name">ReadBack</string><ProtectedString name="Source">
local ds = game:GetService("DataStoreService"):GetDataStore("TestStore")
local ls = Instance.new("Folder")
ls.Name = "leaderstats"
ls.Parent = game:GetService("Players").LocalPlayer
local v = Instance.new("IntValue")
v.Name = "PersistedCoins"
v.Value = ds:GetAsync("Coins")
v.Parent = ls
                        </ProtectedString></ProtectedString_ignore></Properties></Item>
                      </Item>
                    </roblox>
                    """.trimIndent().replace("</ProtectedString_ignore>", "").toByteArray()
                )
            )
            var stats2: Map<String, String> = emptyMap()
            val runtime2 = LuauRuntime(dsCheckPlace, PhysicsWorld(dsCheckPlace), { _, _, _ -> }, { stats2 = it }, dataStoreDir = tempDir)
            runtime2.startAllScripts()
            assertEquals("75", stats2["PersistedCoins"])
            runtime2.stop()
        } finally {
            tempDir.deleteRecursively()
        }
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

        val beamSys = com.example.rbx.engine.BeamTrailSystem(place)
        beamSys.step(0.016f)
        val ribbons = beamSys.snapshotRibbons(Vec3(0f, 10f, 30f))
        assertEquals(1, ribbons.size)
        assertTrue(ribbons.first().vertexCount >= 34)

        // LuauBytecodeInspector check: version 4, typesVersion 1, 2 strings ("print", "hello")
        val bc = byteArrayOf(
            4, 1, 2,
            5, 'p'.code.toByte(), 'r'.code.toByte(), 'i'.code.toByte(), 'n'.code.toByte(), 't'.code.toByte(),
            5, 'h'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte()
        )
        val summary = com.example.rbx.engine.LuauBytecodeInspector.inspect(bc)
        assertNotNull(summary)
        assertEquals(4, summary!!.version)
        assertEquals(2, summary.stringCount)
        assertEquals(listOf("print", "hello"), summary.sampleStrings)
    }

    @Test
    fun testBundledShowcasePlacesParseCleanly() {
        val crossroads = java.io.File("src/main/assets/places/classic_crossroads.rbxlx")
        val obby = java.io.File("src/main/assets/places/neon_ascent_obby.rbxlx")
        if (crossroads.exists()) {
            val place = RbxPlaceLoader.load("cc", "Classic Crossroads", crossroads.inputStream())
            assertTrue(place.beamsAndTrails.isNotEmpty())
            assertTrue(place.highlights.isNotEmpty())
            assertTrue(place.constraints.isNotEmpty())
            assertTrue(place.lighting.atmoDensity > 0f)
        }
        if (obby.exists()) {
            val place = RbxPlaceLoader.load("obby", "Neon Ascent Obby", obby.inputStream())
            assertTrue(place.beamsAndTrails.size >= 2)
            assertTrue(place.highlights.isNotEmpty())
            assertTrue(place.lighting.atmoDensity > 0f)
        }
    }

    @Test
    fun testLuauModernSyntaxAndTypeAnnotations() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">SyntaxTest</string>
                    <ProtectedString name="Source"><![CDATA[
export type VecPair<A, B> = { first: A, second: B }
type NumAlias = number

--[=[
  Multi-line block comment containing ]] and [=[ ignored cleanly
]=]
local function compute<T>(a: number, b: number?): number
    local fallback = if b ~= nil then b else 0
    return (a + fallback) :: NumAlias
end

local multiStr = [=[line1 [[inner]] line2]=]
local binVal = 0b1010
local bigVal = 1_000_000
local sciVal = 1.5e2
local x = 17
x //= 5 -- 3
local divCheck = 17 // 5 -- 3
local modVal = 14
modVal %= 5 -- 4
local powVal = 2
powVal ^= 4 -- 16
local msg = "hi"
msg ..= "!"

local interp = `x={x},bin={binVal},inline={if x > 2 then "ok" else "no"}`

local skipSum = 0
for i = 1, 6 do
    if i % 2 == 0 then
        continue
    end
    skipSum += i
end

local scoped = 10
do
    local scoped = 99
    assert(scoped == 99)
end
assert(scoped == 10)

local function collectVarargs(...: number)
    local cnt = select("#", ...)
    local tail = select(2, ...)
    return cnt, tail
end
local vc, vt = collectVarargs(10, 20, 30)

local function acceptTbl(t: { x: number }): number
    return t.x * 2
end
local sugarRes = acceptTbl { x = 21 }

local dict = { alpha = 4, beta = 6 }
local genSum = 0
for _, v in dict do
    genSum += v
end
local nextSum = 0
for _, v in next, dict do
    nextSum += v
end

local out = Instance.new("StringValue")
out.Name = "Result"
out.Value = `{compute(4, 6)}|{multiStr}|{bigVal}|{sciVal}|{divCheck}|{modVal}|{powVal}|{msg}|{interp}|{skipSum}|{vc}|{vt}|{select(1, "a", "b")}|{sugarRes}|{genSum}|{nextSum}`
out.Parent = workspace
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("syntax", "Syntax Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        val res = place.workspace.findFirstChild("Result")?.valueData?.toString() ?: ""
        assertEquals(
            "10|line1 [[inner]] line2|1000000|150|3|4|16|hi!|x=3,bin=10,inline=ok|9|3|20|a|42|10|10",
            res
        )
    }

    @Test
    fun testLuauSignalsCoroutinesMetamethodsAndStdLibs() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="BindableEvent">
                  <Properties><string name="Name">MyEvent</string></Properties>
                </Item>
                <Item class="BindableFunction">
                  <Properties><string name="Name">MyFunc</string></Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">Publisher</string>
                    <ProtectedString name="Source"><![CDATA[
_G.SharedCounter = 100
shared.Tag = "Blox"

local ev = workspace:WaitForChild("MyEvent")
local fn = workspace:WaitForChild("MyFunc")

fn.OnInvoke = function(a, b)
    return a * b
end

local hits = 0
local conn
conn = ev.Event:Connect(function(n)
    hits += n
end)
assert(conn.Connected == true)

local onceHits = 0
ev.Event:Once(function(n)
    onceHits += n
end)

local waitedVal = 0
task.spawn(function()
    local v = ev.Event:Wait()
    waitedVal = v
end)

ev:Fire(5)
assert(hits == 5 and onceHits == 5 and waitedVal == 5)
conn:Disconnect()
assert(conn.Connected == false)
ev:Fire(7)
assert(hits == 5 and onceHits == 5)

local invoked = fn:Invoke(6, 7)

-- table.* & freeze/pcall/xpcall
local arr = table.create(3, 10)
table.move(arr, 1, 2, 4)
assert(#arr == 5)
local nums = { 5, 1, 4, 2, 3 }
table.sort(nums, function(a, b) return a > b end)
local packed = table.pack(10, 20, 30)
local u1, u2, u3 = table.unpack(packed, 1, 3)

local frozen = table.freeze({ a = 1 })
assert(table.isfrozen(frozen) == true)
local okFreeze, errFreeze = pcall(function()
    frozen.a = 2
end)
assert(okFreeze == false)
local okXp, resXp = xpcall(function()
    error("boom")
end, function(e)
    return "handled:" .. tostring(e)
end)
assert(okXp == false and string.find(resXp, "handled:") ~= nil)

-- math.* & os.* & DateTime
local nVal = math.noise(0.5, 1.2, -0.3)
assert(math.sign(-9) == -1 and math.atan2(1, 0) > 1.5 and math.huge > 1e300)
local unixTs = DateTime.now().UnixTimestamp
local clk = os.clock()
assert(unixTs > 1500000000 and clk >= 0)

-- Metamethods
local mt = {
    __tostring = function(self) return "Box(" .. tostring(self.v) .. ")" end,
    __len = function(self) return self.v * 2 end,
    __eq = function(a, b) return a.v == b.v end,
    __lt = function(a, b) return a.v < b.v end,
    __concat = function(a, b) return tostring(a) .. "+" .. tostring(b) end,
    __unm = function(a) return -a.v end
}
local b1 = setmetatable({ v = 4 }, mt)
local b2 = setmetatable({ v = 4 }, mt)
local b3 = setmetatable({ v = 9 }, mt)
assert(tostring(b1) == "Box(4)")
assert(#b1 == 8)
assert(b1 == b2 and b1 < b3)
assert((b1 .. "!") == "Box(4)+!")
assert(-b1 == -4)

-- task.cancel
local cancelledRan = false
local handle = task.delay(0.1, function()
    cancelledRan = true
end)
task.cancel(handle)
task.delay(0.2, function()
    local cancelOut = Instance.new("BoolValue")
    cancelOut.Name = "CancelledCleanly"
    cancelOut.Value = not cancelledRan
    cancelOut.Parent = workspace
end)

local out = Instance.new("StringValue")
out.Name = "StdResult"
out.Value = `{invoked}|{nums[1]},{nums[5]}|{u1 + u2 + u3}|{tostring(nVal >= -1 and nVal <= 1)}`
out.Parent = workspace
                    ]]></ProtectedString>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">Reader</string>
                    <ProtectedString name="Source"><![CDATA[
local out = Instance.new("StringValue")
out.Name = "SharedResult"
out.Value = `{_G.SharedCounter}|{shared.Tag}`
out.Parent = workspace
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("stdlib", "StdLib Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()
        // Advance runtime past 0.25s so cancelled task would have run if not cancelled, and verification delay fires
        repeat (20) { runtime.step(0.016f) }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("42|5,1|60|true", place.workspace.findFirstChild("StdResult")?.valueData)
        assertEquals("100|Blox", place.workspace.findFirstChild("SharedResult")?.valueData)
        assertEquals(true, place.workspace.findFirstChild("CancelledCleanly")?.valueData)
    }

    @Test
    fun testLuauRobloxInstancesAttributesSpatialCameraAndMoveTo() {
        val xml = """
            <roblox version="4">
              <Item class="ReplicatedFirst">
                <Properties><string name="Name">ReplicatedFirst</string></Properties>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">BootFirst</string>
                    <ProtectedString name="Source"><![CDATA[
_G.BootOrder = "First"
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part" referent="RBX_P0">
                  <Properties>
                    <string name="Name">BoxA</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>2</Y><Z>-10</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Model" referent="RBX_RIG">
                  <Properties><string name="Name">RigModel</string></Properties>
                  <Item class="Part" referent="RBX_A">
                    <Properties>
                      <string name="Name">PartA</string>
                      <bool name="Anchored">true</bool>
                      <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>40</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="Part" referent="RBX_B">
                    <Properties>
                      <string name="Name">PartB</string>
                      <bool name="Anchored">true</bool>
                      <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>42</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="WeldConstraint" referent="RBX_W">
                    <Properties>
                      <string name="Name">ABWeld</string>
                      <Ref name="Part0">RBX_A</Ref>
                      <Ref name="Part1">RBX_B</Ref>
                    </Properties>
                  </Item>
                </Item>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">ApiTest</string>
                    <ProtectedString name="Source"><![CDATA[
local bootOrder = (_G.BootOrder or "") .. "->Workspace"
local HttpService = game:GetService("HttpService")
local Players = game:GetService("Players")

-- Attributes + Signals + Hierarchy helpers
local folder = Instance.new("Folder")
folder.Name = "AttrHolder"
local addedCount = 0
local removedCount = 0
local nameChanges = 0
folder.ChildAdded:Connect(function() addedCount += 1 end)
folder.ChildRemoved:Connect(function() removedCount += 1 end)
folder:GetPropertyChangedSignal("Name"):Connect(function() nameChanges += 1 end)

local attrChanges = 0
folder:GetAttributeChangedSignal("Score"):Connect(function() attrChanges += 1 end)
folder:SetAttribute("Score", 25)
folder:SetAttribute("Mode", "Pro")
local attrs = folder:GetAttributes()
assert(folder:GetAttribute("Score") == 25 and attrs.Mode == "Pro" and attrChanges == 1)

local tempChild = Instance.new("Folder")
tempChild.Name = "Temp"
tempChild.Parent = folder
folder.Parent = workspace
assert(tempChild:FindFirstAncestor("Workspace") == workspace)
assert(tempChild:IsDescendantOf(workspace))
folder.Name = "RenamedHolder"
folder:ClearAllChildren()
assert(addedCount == 1 and removedCount == 1 and nameChanges == 1)

-- WaitForChild async suspension
task.spawn(function()
    local late = workspace:WaitForChild("LateChild", 2)
    local wfOut = Instance.new("StringValue")
    wfOut.Name = "WaitResult"
    wfOut.Value = if late ~= nil then late.Name else "MISSING"
    wfOut.Parent = workspace
end)
task.delay(0.1, function()
    local c = Instance.new("Folder")
    c.Name = "LateChild"
    c.Parent = workspace
end)

-- Clone with internal Ref remapping
local rig = workspace:FindFirstChild("RigModel")
local cloned = rig:Clone()
local clonedA = cloned:FindFirstChild("PartA")
local clonedB = cloned:FindFirstChild("PartB")
local clonedWeld = cloned:FindFirstChild("ABWeld")
assert(clonedWeld.Part0 == clonedA and clonedWeld.Part1 == clonedB)
assert(clonedA ~= rig:FindFirstChild("PartA"))

-- HttpService
local encoded = HttpService:JSONEncode({ hello = "world", n = 7 })
local decoded = HttpService:JSONDecode(encoded)
local guid = HttpService:GenerateGUID(false)
local urlEnc = HttpService:UrlEncode("a b+c")
assert(decoded.hello == "world" and decoded.n == 7 and #guid == 36 and urlEnc == "a%20b%2Bc", "http:" .. urlEnc)

-- Camera & WorldToViewportPoint + CFrame.fromMatrix + Spatial Overlap
local cam = workspace.CurrentCamera
cam.CFrame = CFrame.new(0, 2, 0)
local vp, onScreen = cam:WorldToViewportPoint(Vector3.new(0, 2, -10))
assert(onScreen == true and vp.Z > 9, "cam:" .. tostring(onScreen) .. ":" .. tostring(vp.Z))

local cfM = CFrame.fromMatrix(Vector3.new(1, 2, 3), Vector3.new(1, 0, 0), Vector3.new(0, 1, 0))
local rx, ry, rz = cfM:ToEulerAnglesXYZ()
assert(math.abs(rx) < 0.01 and math.abs(ry) < 0.01 and math.abs(rz) < 0.01, "cf")

local ovParams = OverlapParams.new()
ovParams.FilterType = Enum.RaycastFilterType.Include
ovParams.FilterDescendantsInstances = { workspace:FindFirstChild("BoxA") }
local hits = workspace:GetPartBoundsInBox(CFrame.new(0, 2, -10), Vector3.new(6, 6, 6), ovParams)
assert(#hits == 1 and hits[1].Name == "BoxA", "hits:" .. tostring(#hits))

-- Humanoid:MoveTo
local char = Players.LocalPlayer.Character
char.Humanoid:MoveTo(Vector3.new(10, 0, 0))

local out = Instance.new("StringValue")
out.Name = "ApiResult"
out.Value = `{bootOrder}|{#hits}|{decoded.n}`
out.Parent = workspace
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("api", "API Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val startX = physics.avatarPos.x
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()
        repeat(15) {
            runtime.step(0.016f)
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("First->Workspace|1|7", place.workspace.findFirstChild("ApiResult")?.valueData)
        assertEquals("LateChild", place.workspace.findFirstChild("WaitResult")?.valueData)
        assertTrue("Humanoid:MoveTo should advance avatar towards +X", physics.avatarPos.x > startX + 0.5f)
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

-- Also load and play an animation on LocalPlayer Humanoid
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

        // Step ~0.25s -> midpoint pose applied to Motor6D and avatarPoseOverrides
        repeat(16) {
            runtime.step(0.016f)
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }
        val npcRig = place.workspace.findFirstChild("NpcRig")!!
        val shoulder = npcRig.findFirstChild("Right Shoulder")!!
        assertTrue("Motor6D.Transform should animate upward on Y", shoulder.motorTransform.position.y > 0.5f)
        assertTrue("PhysicsWorld avatarPoseOverrides should receive animated limb pose", physics.avatarPoseOverrides.containsKey("Right Arm"))

        // Finish animation duration > 0.7s so Stopped & KeyframeReached & MarkerReached all fire
        repeat(36) { runtime.step(0.016f) }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("Strike;|SlashNow|true", place.workspace.findFirstChild("AnimOut")?.valueData)
    }

    @Test
    fun testGuiLayoutsUIPageLayoutUIGradientAndTextBox() {
        val xml = """
            <roblox version="4">
              <Item class="StarterGui">
                <Properties><string name="Name">StarterGui</string></Properties>
                <Item class="ScreenGui">
                  <Properties><string name="Name">Hud</string></Properties>
                  <Item class="Frame">
                    <Properties>
                      <string name="Name">Card</string>
                      <UDim2 name="Size"><XS>0</XS><XO>240</XO><YS>0</YS><YO>160</YO></UDim2>
                    </Properties>
                    <Item class="UIGradient">
                      <Properties>
                        <string name="Name">Grad</string>
                        <ColorSequence name="Color">0 1 0 0 0 0.5 0 1 0 0 1 0 0 1 0</ColorSequence>
                        <float name="Rotation">45</float>
                      </Properties>
                    </Item>
                    <Item class="UIPageLayout">
                      <Properties><string name="Name">Pager</string></Properties>
                    </Item>
                    <Item class="Frame"><Properties><string name="Name">Page0</string><int name="LayoutOrder">1</int></Properties></Item>
                    <Item class="Frame"><Properties><string name="Name">Page1</string><int name="LayoutOrder">2</int></Properties></Item>
                  </Item>
                  <Item class="TextBox">
                    <Properties>
                      <string name="Name">SearchBox</string>
                      <string name="PlaceholderText">Search...</string>
                      <bool name="ClearTextOnFocus">true</bool>
                    </Properties>
                  </Item>
                </Item>
              </Item>
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">GuiTester</string>
                    <ProtectedString name="Source"><![CDATA[
local plr = game:GetService("Players").LocalPlayer
local hud = plr.PlayerGui:WaitForChild("Hud")
local card = hud:FindFirstChild("Card")
local grad = card:FindFirstChild("Grad")
local pager = card:FindFirstChild("Pager")
local tb = hud:FindFirstChild("SearchBox")

local kps = grad.Color.Keypoints
assert(#kps == 3 and math.abs(grad.Rotation - 45) < 0.01, "grad")

local pFirst = pager.CurrentPage.Name
pager:Next()
local pSecond = pager.CurrentPage.Name
pager:JumpToIndex(0)
local pBack = pager.CurrentPage.Name

local boxChanged = ""
local focusLostEnter = nil
tb:GetPropertyChangedSignal("Text"):Connect(function()
    boxChanged = tb.Text
end)
tb.FocusLost:Connect(function(enterPressed)
    focusLostEnter = enterPressed
end)

_G._TestBoxId = tb
task.delay(0.2, function()
    local out = Instance.new("StringValue")
    out.Name = "GuiOut"
    out.Value = `{pFirst}->{pSecond}->{pBack}|{#kps}|{boxChanged}|{tostring(focusLostEnter)}`
    out.Parent = workspace
end)
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("gui", "GUI Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        var guiRefreshes = 0
        val runtime = LuauRuntime(
            place = place,
            physics = physics,
            onConsoleLog = { lvl, src, msg ->
                if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
            },
            onGuiChanged = { guiRefreshes++ }
        )
        runtime.startAllScripts()

        val tbInst = runtime.playerGui.getDescendants().first { it.name == "SearchBox" }
        runtime.fireTextBoxFocused(tbInst.id)
        runtime.updateTextBoxText(tbInst.id, "Sword")
        runtime.fireTextBoxFocusLost(tbInst.id, enterPressed = true)

        repeat(20) { runtime.step(0.016f) }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertTrue("GUI change notifications should trigger", guiRefreshes >= 2)
        assertEquals("Page0->Page1->Page0|3|Sword|true", place.workspace.findFirstChild("GuiOut")?.valueData)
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

-- Raycast hits Ball center vs misses corner outside radius
local ballHit = workspace:Raycast(Vector3.new(20, 10, 0), Vector3.new(0, -20, 0))
local ballCornerMiss = workspace:Raycast(Vector3.new(21.9, 10, 1.9), Vector3.new(0, -20, 0))
assert(ballHit ~= nil and ballHit.Instance.Name == "UnitBall", "ballHit")
assert(ballCornerMiss == nil or ballCornerMiss.Instance.Name == "Floor", "ballCornerMiss should miss sphere corner")

-- Wedge raycast from above at center hits sloped face with upward & -Z normal; horizontal ray through empty upper-front void misses wedge
local wedgeHit = workspace:Raycast(Vector3.new(30, 10, 0), Vector3.new(0, -20, 0))
local wedgeMiss = workspace:Raycast(Vector3.new(27, 3.5, -1.5), Vector3.new(8, 0, 0))
assert(wedgeHit ~= nil and wedgeHit.Instance.Name == "RampWedge" and wedgeHit.Normal.Y > 0.5 and wedgeHit.Normal.Z < -0.5, "wedgeSlope")
assert(wedgeMiss == nil, "wedge empty upper-front should miss wedge")

-- Cylinder raycast along X axis hits curved mantle, corner ray outside radius (1.6^2 + 1.6^2 > 4) misses
local cylHit = workspace:Raycast(Vector3.new(40, 10, 0), Vector3.new(0, -20, 0))
local cylCornerMiss = workspace:Raycast(Vector3.new(35, 3.6, 1.6), Vector3.new(10, 0, 0))
assert(cylHit ~= nil and cylHit.Instance.Name == "RollCyl", "cylHit")
assert(cylCornerMiss == nil, "cylCornerMiss")

-- Overlap GetPartsInPart on dynamic probe intersecting Ball vs outside corner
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

-- Test Humanoid.PlatformStand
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

        // Snap avatar onto KartSeat so VehicleSeat drives
        val seat = place.workspace.findFirstChild("KartSeat")!!
        val chassis = place.workspace.findFirstChild("KartChassis")!!
        val startSeatZ = seat.cframe.position.z
        val startChassisZ = chassis.cframe.position.z
        physics.teleportAvatarTo(seat.cframe.position + Vec3(0f, 1.2f, 0f))

        // Step physics & check avatar sits + VehicleSeat moves forward + stacked boxes stay stable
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

    private fun int32ZigZag(v: Int): Int = (v shl 1) xor (v shr 31)
    private fun int64ZigZag(v: Long): Long = (v shl 1) xor (v shr 63)

    private fun writeTransformedInts(values: IntArray): ByteArray {
        val b = ByteArray(values.size * 4)
        for (idx in values.indices) {
            val v = values[idx]
            b[idx] = ((v ushr 24) and 0xFF).toByte()
            b[values.size + idx] = ((v ushr 16) and 0xFF).toByte()
            b[values.size * 2 + idx] = ((v ushr 8) and 0xFF).toByte()
            b[values.size * 3 + idx] = (v and 0xFF).toByte()
        }
        return b
    }

    private fun writeTransformedLongs(values: LongArray): ByteArray {
        val b = ByteArray(values.size * 8)
        for (idx in values.indices) {
            val v = values[idx]
            for (s in 0 until 8) {
                b[s * values.size + idx] = ((v ushr (56 - s * 8)) and 0xFFL).toByte()
            }
        }
        return b
    }

    private fun writeTransformedFloats(values: FloatArray): ByteArray {
        val ints = IntArray(values.size) { i ->
            val raw = java.lang.Float.floatToRawIntBits(values[i])
            (raw shl 1) or (raw ushr 31)
        }
        return writeTransformedInts(ints)
    }

    @Test
    fun testBinaryRbxlModernTypesAndGenericRefs() {
        // Build a synthetic binary .rbxl with:
        // 0: Workspace, 1: Model, 2: Part (TargetPart), 3: ObjectValue, 4: RayValue, 5: MeshPart
        val out = ByteArrayOutputStream()
        out.write(
            byteArrayOf(
                0x3C, 0x72, 0x6F, 0x62, 0x6C, 0x6F, 0x78, 0x21,
                0x89.toByte(), 0xFF.toByte(), 0x0D, 0x0A, 0x1A, 0x0A
            )
        )
        val hdr = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(0) // version
        hdr.putInt(6)   // classCount
        hdr.putInt(6)   // instanceCount
        hdr.putLong(0)  // reserved
        out.write(hdr.array())

        fun writeInstChunk(classIdx: Int, clsName: String, refId: Int, isService: Boolean) {
            val p = ByteArrayOutputStream()
            val hdrB = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            hdrB.putInt(classIdx)
            val cb = clsName.toByteArray(StandardCharsets.UTF_8)
            hdrB.putInt(cb.size)
            p.write(hdrB.array())
            p.write(cb)
            p.write(if (isService) 1 else 0)
            p.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array()) // count = 1
            p.write(writeTransformedInts(intArrayOf(int32ZigZag(refId)))) // interleaved delta ref
            if (isService) p.write(1)
            writeChunk(out, "INST", p.toByteArray())
        }

        writeInstChunk(0, "Workspace", 0, true)
        writeInstChunk(1, "Model", 1, false)
        writeInstChunk(2, "Part", 2, false)
        writeInstChunk(3, "ObjectValue", 3, false)
        writeInstChunk(4, "RayValue", 4, false)
        writeInstChunk(5, "MeshPart", 5, false)

        fun propHeader(classIdx: Int, name: String, typeId: Int): ByteArrayOutputStream {
            val p = ByteArrayOutputStream()
            val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(classIdx)
            val nb = name.toByteArray(StandardCharsets.UTF_8)
            b.putInt(nb.size)
            p.write(b.array())
            p.write(nb)
            p.write(typeId)
            return p
        }

        // Part.Name = "TargetPart"
        propHeader(2, "Name", 0x01).apply {
            val sb = "TargetPart".toByteArray(StandardCharsets.UTF_8)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(sb.size).array())
            write(sb)
            writeChunk(out, "PROP", toByteArray())
        }
        // Part.Size = (4, 6, 8)
        propHeader(2, "size", 0x10).apply {
            write(byteArrayOf(0x01)) // identity rot id=1
            write(writeTransformedFloats(floatArrayOf(0f)))
            write(writeTransformedFloats(floatArrayOf(0f)))
            write(writeTransformedFloats(floatArrayOf(0f)))
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(2, "size", 0x0E).apply {
            write(writeTransformedFloats(floatArrayOf(4f)))
            write(writeTransformedFloats(floatArrayOf(6f)))
            write(writeTransformedFloats(floatArrayOf(8f)))
            writeChunk(out, "PROP", toByteArray())
        }

        // Model.PrimaryPart = ref 2
        propHeader(1, "PrimaryPart", 0x13).apply {
            write(writeTransformedInts(intArrayOf(int32ZigZag(2))))
            writeChunk(out, "PROP", toByteArray())
        }
        // Model.WorldPivot (0x1E OptionalCoordinateFrame): CFrame data first, then 0x02 Bool marker, then hasValue=1
        propHeader(1, "WorldPivot", 0x1E).apply {
            write(byteArrayOf(0x01)) // identity rot id=1
            write(writeTransformedFloats(floatArrayOf(12f)))
            write(writeTransformedFloats(floatArrayOf(5f)))
            write(writeTransformedFloats(floatArrayOf(-3f)))
            write(0x02) // Studio Bool type marker before hasValue array
            write(byteArrayOf(0x01)) // presence flag = true
            writeChunk(out, "PROP", toByteArray())
        }

        // ObjectValue.Value = ref 2 (Part TargetPart)
        propHeader(3, "Value", 0x13).apply {
            write(writeTransformedInts(intArrayOf(int32ZigZag(2))))
            writeChunk(out, "PROP", toByteArray())
        }
        // ObjectValue Int64 custom prop 0x1B = 9876543210123L
        propHeader(3, "BigCount", 0x1B).apply {
            write(writeTransformedLongs(longArrayOf(int64ZigZag(9876543210123L))))
            writeChunk(out, "PROP", toByteArray())
        }

        // RayValue.Value (0x08 Ray) + Rect2D custom prop (0x18)
        propHeader(4, "Value", 0x08).apply {
            val rb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            rb.putFloat(1f); rb.putFloat(2f); rb.putFloat(3f)
            rb.putFloat(0f); rb.putFloat(1f); rb.putFloat(0f)
            write(rb.array())
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(4, "ClipRect", 0x18).apply {
            write(writeTransformedFloats(floatArrayOf(10f)))
            write(writeTransformedFloats(floatArrayOf(20f)))
            write(writeTransformedFloats(floatArrayOf(110f)))
            write(writeTransformedFloats(floatArrayOf(220f)))
            writeChunk(out, "PROP", toByteArray())
        }

        // MeshPart.MeshContent (0x22 Content with URI) + Capabilities (0x21)
        propHeader(5, "MeshContent", 0x22).apply {
            val uriBytes = "rbxassetid://99887766".toByteArray(StandardCharsets.UTF_8)
            write(writeTransformedInts(intArrayOf(1))) // sourceType = 1 (Uri)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array()) // uriCount = 1
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(uriBytes.size).array())
            write(uriBytes)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array()) // objCount = 0
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array()) // extObjCount = 0
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(5, "Capabilities", 0x21).apply {
            write(writeTransformedLongs(longArrayOf(0x15L)))
            writeChunk(out, "PROP", toByteArray())
        }

        // PRNT chunk: version(0), count(6), children(0..5), parents(-1, 0, 1, 0, 0, 0)
        ByteArrayOutputStream().apply {
            write(0)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(6).array())
            write(writeTransformedInts(intArrayOf(int32ZigZag(0), int32ZigZag(1), int32ZigZag(1), int32ZigZag(1), int32ZigZag(1), int32ZigZag(1))))
            // parent deltas: -1, then 0 - (-1) = 1, 1 - 0 = 1, 0 - 1 = -1, 0 - 0 = 0, 0 - 0 = 0
            write(writeTransformedInts(intArrayOf(int32ZigZag(-1), int32ZigZag(1), int32ZigZag(1), int32ZigZag(-1), int32ZigZag(0), int32ZigZag(0))))
            writeChunk(out, "PRNT", toByteArray())
        }
        writeChunk(out, "END\u0000", ByteArray(0))

        val place = RbxPlaceLoader.load("bin_modern", "Binary Modern", ByteArrayInputStream(out.toByteArray()))
        val model = place.workspace.findFirstChild("Model")!!
        val targetPart = model.findFirstChild("TargetPart")!!
        val objVal = place.workspace.findFirstChild("ObjectValue")!!
        val rayVal = place.workspace.findFirstChild("RayValue")!!
        val meshPart = place.workspace.findFirstChild("MeshPart")!!

        assertEquals(targetPart, model.primaryPart)
        assertNotNull(model.worldPivot)
        assertEquals(12f, model.worldPivot!!.position.x, 0.01f)
        assertEquals(targetPart, objVal.valueData)
        assertEquals(9876543210123L, objVal.properties["BigCount"])
        val decodedRay = rayVal.valueData as com.example.rbx.model.RbxRay
        assertEquals(Vec3(1f, 2f, 3f), decodedRay.origin)
        assertEquals(Vec3(0f, 1f, 0f), decodedRay.direction)
        val decodedRect = rayVal.properties["ClipRect"] as com.example.rbx.model.RbxRect
        assertEquals(100f, decodedRect.width, 0.01f)
        assertEquals(200f, decodedRect.height, 0.01f)
        assertEquals("rbxassetid://99887766", meshPart.meshId)
        assertEquals(0x15L, meshPart.properties["Capabilities"])
    }

    @Test
    fun testRunContextStarterCharacterModelsSpatialCastsAndChanged() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Model">
                  <Properties><string name="Name">GateModel</string></Properties>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">PillarA</string>
                      <bool name="Anchored">true</bool>
                      <bool name="CanQuery">true</bool>
                      <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>0</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                  <Item class="Part">
                    <Properties>
                      <string name="Name">PillarB</string>
                      <bool name="Anchored">true</bool>
                      <bool name="CanQuery">false</bool>
                      <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                      <CoordinateFrame name="CFrame"><X>10</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                    </Properties>
                  </Item>
                </Item>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">WorldMain</string>
                    <ProtectedString name="Source"><![CDATA[
local Players = game:GetService("Players")
local lp = Players.LocalPlayer
assert(lp.UserId == 1, "UserId should be 1")
local char = lp.Character
assert(char ~= nil and char:FindFirstChild("HumanoidRootPart") ~= nil, "Real HRP expected")
assert(Players:GetPlayerFromCharacter(char) == lp, "GetPlayerFromCharacter should map back to LocalPlayer")

-- Model PivotTo, GetBoundingBox, GetExtentsSize
local gate = workspace:WaitForChild("GateModel")
local pA = gate:FindFirstChild("PillarA")
gate.PrimaryPart = pA
local boxCf, boxSz = gate:GetBoundingBox()
assert(boxSz.X > 13.9 and boxSz.Y > 3.9, "GetBoundingBox extents mismatch")
gate:PivotTo(CFrame.new(50, 10, 0))
assert((pA.Position - Vector3.new(50, 10, 0)).Magnitude < 0.01, "Model:PivotTo should translate child parts")

-- Spherecast & Blockcast + CanQuery filtering
local sHit = workspace:Spherecast(Vector3.new(50, 22, 0), 1.5, Vector3.new(0, -30, 0))
assert(sHit ~= nil and sHit.Instance == pA, "Spherecast should hit PillarA")
local ghostHit = workspace:Raycast(Vector3.new(60, 20, 0), Vector3.new(0, -30, 0))
assert(ghostHit == nil, "CanQuery=false PillarB should be ignored by default Raycast")
local radParts = workspace:GetPartBoundsInRadius(Vector3.new(50, 10, 0), 3)
assert(#radParts == 1 and radParts[1] == pA, "GetPartBoundsInRadius should find PillarA only")

-- ValueBase Changed + Instance.Changed + AncestryChanged
local nv = Instance.new("NumberValue")
nv.Name = "ScoreVal"
local seenVal = nil
local ancestryCount = 0
nv.Changed:Connect(function(newVal)
    seenVal = newVal
end)
nv.AncestryChanged:Connect(function(inst, parent)
    ancestryCount += 1
end)
nv.Parent = workspace
nv.Value = 42.5
task.wait()
assert(seenVal == 42.5, "NumberValue.Changed should pass new value")
assert(ancestryCount >= 1, "AncestryChanged should fire")

local out = Instance.new("StringValue", workspace)
out.Name = "CharModelOut"
out.Value = "OK"
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="ServerStorage">
                <Properties><string name="Name">ServerStorage</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">StoredLegacyScript</string>
                    <token name="RunContext">0</token>
                    <ProtectedString name="Source"><![CDATA[
local marker = Instance.new("BoolValue", workspace)
marker.Name = "LegacyStoredRan"
marker.Value = true
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="ReplicatedStorage">
                <Properties><string name="Name">ReplicatedStorage</string></Properties>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">RepClientRunContext</string>
                    <token name="RunContext">2</token>
                    <ProtectedString name="Source"><![CDATA[
local marker = Instance.new("BoolValue", workspace)
marker.Name = "RepRunContextRan"
marker.Value = true
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterPlayer">
                <Properties><string name="Name">StarterPlayer</string></Properties>
                <Item class="StarterCharacterScripts">
                  <Properties><string name="Name">StarterCharacterScripts</string></Properties>
                  <Item class="LocalScript">
                    <Properties>
                      <string name="Name">CharBoost</string>
                      <ProtectedString name="Source"><![CDATA[
local char = script.Parent
local hum = char:FindFirstChild("Humanoid")
assert(hum ~= nil, "StarterCharacterScripts script parent must be Character with Humanoid")
local tag = Instance.new("BoolValue", workspace)
tag.Name = "StarterCharRan"
tag.Value = true
                      ]]></ProtectedString>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("rc1", "RunContext", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()
        repeat(6) { runtime.step(0.016f) }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("OK", place.workspace.findFirstChild("CharModelOut")?.valueData)
        assertEquals(null, place.workspace.findFirstChild("LegacyStoredRan"))
        assertEquals(true, place.workspace.findFirstChild("RepRunContextRan")?.valueData)
        assertEquals(true, place.workspace.findFirstChild("StarterCharRan")?.valueData)
    }

    @Test
    fun testLuau1To1LibrariesBufferRandomBrickColorAndMetamethods() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="ModuleScript">
                  <Properties>
                    <string name="Name">FalseModule</string>
                    <ProtectedString name="Source"><![CDATA[
_G.ModRuns = (_G.ModRuns or 0) + 1
return false
                    ]]></ProtectedString>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">LibTest</string>
                    <ProtectedString name="Source"><![CDATA[
-- 1. require() caching falsy return without re-running
local m = workspace:FindFirstChild("FalseModule")
assert(require(m) == false and require(m) == false and _G.ModRuns == 1, "Module cache should store false/nil")

-- 2. buffer library + #buf
local buf = buffer.create(12)
assert(#buf == 12 and typeof(buf) == "buffer", "buffer len/typeof")
buffer.writei32(buf, 0, -4242)
buffer.writef32(buf, 4, 3.5)
buffer.writestring(buf, 8, "ABXY")
assert(buffer.readi32(buf, 0) == -4242, "buffer readi32")
assert(math.abs(buffer.readf32(buf, 4) - 3.5) < 0.001, "buffer readf32")
assert(buffer.readstring(buf, 8, 4) == "ABXY", "buffer readstring")
buffer.writebits(buf, 0, 5, 21)
assert(buffer.readbits(buf, 0, 5) == 21, "buffer bitfields")

-- 3. Random.new determinism + Shuffle + NextUnitVector
local r1 = Random.new(12345)
local r2 = r1:Clone()
assert(r1:NextInteger(1, 1000) == r2:NextInteger(1, 1000), "Random Clone deterministic")
local uv = r1:NextUnitVector()
assert(math.abs(uv.Magnitude - 1) < 0.001, "NextUnitVector length 1")
local deck = {1, 2, 3, 4, 5}
r1:Shuffle(deck)
assert(#deck == 5, "Shuffle preserves length")

-- 4. BrickColor, Color3 hex/HSV, Ray, Rect, Vector3, CFrame, UDim2
local p = Instance.new("Part", workspace)
p.BrickColor = BrickColor.new("Bright red")
assert(p.BrickColor.Name == "Bright red" and typeof(p.BrickColor) == "BrickColor", "BrickColor property")
local cHex = Color3.fromHex("#336699")
assert(cHex:ToHex() == "336699", "Color3 hex roundtrip")
local h, s, v = Color3.new(1, 0, 0):ToHSV()
assert(math.abs(v - 1) < 0.01 and math.abs(s - 1) < 0.01, "ToHSV")

local ray = Ray.new(Vector3.new(0, 0, 0), Vector3.new(10, 0, 0))
assert((ray:ClosestPoint(Vector3.new(4, 3, 0)) - Vector3.new(4, 0, 0)).Magnitude < 0.01, "Ray ClosestPoint")
local rc = Rect.new(10, 20, 50, 80)
assert(rc.Width == 40 and rc.Height == 60, "Rect dims")

assert(Vector3.new(-3, 4, -5):Abs() == Vector3.new(3, 4, 5), "Vector3:Abs")
local cf = CFrame.new(1, 2, 3)
local x, y, z, r00 = cf:GetComponents()
assert(x == 1 and y == 2 and z == 3 and r00 == 1, "CFrame:GetComponents")
local uSum = UDim2.new(0.2, 10, 0, 0) + UDim2.new(0.3, 5, 0.5, 2)
assert(math.abs(uSum.X.Scale - 0.5) < 0.001 and uSum.X.Offset == 15, "UDim2 +")

-- 5. math.map, debug, table.maxn, TweenService:GetValue
assert(math.map(5, 0, 10, 100, 200) == 150, "math.map")
assert(type(debug.traceback()) == "string", "debug.traceback")
local sparse = {[1] = "a", [7] = "b"}
assert(table.maxn(sparse) == 7, "table.maxn")
local TweenService = game:GetService("TweenService")
assert(TweenService:GetValue(0.5, Enum.EasingStyle.Linear, Enum.EasingDirection.In) == 0.5, "TweenService:GetValue")

-- 6. __iter metamethod, __call method, single-eval compound assign, \u{} & \z escapes
local uni = "\u{0041}\u{0042}\z
    C"
assert(uni == "ABC", "Unicode & \\z escape: " .. uni)

local seqObj = setmetatable({items = {"x", "y"}}, {
    __iter = function(self)
        local i = 0
        return function()
            i += 1
            if self.items[i] then return i, self.items[i] end
        end
    end
})
local joined = ""
for idx, val in seqObj do
    joined = joined .. tostring(idx) .. val
end
assert(joined == "1x2y", "__iter failed: " .. joined)

local hits = 0
local boxes = { {v = 10}, {v = 20} }
local function nextIdx()
    hits += 1
    return 2
end
boxes[nextIdx()].v += 5
assert(hits == 1 and boxes[2].v == 25, "Compound assign should evaluate target base once")

-- 7. GuiObject:TweenPosition
local sg = Instance.new("ScreenGui", Players.LocalPlayer.PlayerGui)
local lbl = Instance.new("TextLabel", sg)
lbl.Position = UDim2.new(0, 0, 0, 0)
lbl:TweenPosition(UDim2.new(1, 0, 0, 0), Enum.EasingDirection.Out, Enum.EasingStyle.Linear, 0.1)
task.wait(0.2)
assert(lbl.Position.X.Scale > 0.9, "GuiObject:TweenPosition should animate Position")

local out = Instance.new("StringValue", workspace)
out.Name = "Luau1To1Out"
out.Value = "OK"
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("luau1to1", "Luau 1:1", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()
        repeat(20) { runtime.step(0.016f) }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("OK", place.workspace.findFirstChild("Luau1To1Out")?.valueData)
    }

    @Test
    fun testLargeBinaryRbxlTypesPhysicalPropsAttributesAndSharedMesh() {
        val out = ByteArrayOutputStream()
        out.write(
            byteArrayOf(
                0x3C, 0x72, 0x6F, 0x62, 0x6C, 0x6F, 0x78, 0x21,
                0x89.toByte(), 0xFF.toByte(), 0x0D, 0x0A, 0x1A, 0x0A
            )
        )
        val hdr = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(0) // version
        hdr.putInt(3)   // classCount: Workspace, Part, Terrain
        hdr.putInt(3)   // instanceCount
        hdr.putLong(0)
        out.write(hdr.array())

        fun writeInstChunk(classIdx: Int, clsName: String, refId: Int, isService: Boolean) {
            val p = ByteArrayOutputStream()
            val hdrB = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            hdrB.putInt(classIdx)
            val cb = clsName.toByteArray(StandardCharsets.UTF_8)
            hdrB.putInt(cb.size)
            p.write(hdrB.array())
            p.write(cb)
            p.write(if (isService) 1 else 0)
            p.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array())
            p.write(writeTransformedInts(intArrayOf(int32ZigZag(refId))))
            if (isService) p.write(1)
            writeChunk(out, "INST", p.toByteArray())
        }

        writeInstChunk(0, "Workspace", 0, true)
        writeInstChunk(1, "Part", 1, false)
        writeInstChunk(2, "Terrain", 2, false)

        fun propHeader(classIdx: Int, name: String, typeId: Int): ByteArrayOutputStream {
            val p = ByteArrayOutputStream()
            val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(classIdx)
            val nb = name.toByteArray(StandardCharsets.UTF_8)
            b.putInt(nb.size)
            p.write(b.array())
            p.write(nb)
            p.write(typeId)
            return p
        }

        // Part.CustomPhysicalProperties (0x19) with bit 0x02 AcousticAbsorption flag + 6 floats
        propHeader(1, "CustomPhysicalProperties", 0x19).apply {
            val pb = ByteBuffer.allocate(1 + 24).order(ByteOrder.LITTLE_ENDIAN)
            pb.put(0x03.toByte()) // CustomPhysics + AcousticAbsorption bits
            pb.putFloat(2.5f)  // density
            pb.putFloat(0.45f) // friction
            pb.putFloat(0.8f)  // elasticity
            pb.putFloat(1.0f)  // frictionWeight
            pb.putFloat(1.0f)  // elasticityWeight
            pb.putFloat(0.33f) // acousticAbsorption
            write(pb.array())
            writeChunk(out, "PROP", toByteArray())
        }

        // Part.Vector2int16 property (0x0F)
        propHeader(1, "GridCell", 0x0F).apply {
            val v2b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            v2b.putShort((-12).toShort())
            v2b.putShort(34.toShort())
            write(v2b.array())
            writeChunk(out, "PROP", toByteArray())
        }

        // Part.AttributesSerialize with Int32 (0x06) and NumberRange (0x1A)
        propHeader(1, "AttributesSerialize", 0x01).apply {
            val attrOut = ByteArrayOutputStream()
            attrOut.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(2).array())
            fun writeKey(k: String) {
                val kb = k.toByteArray(StandardCharsets.UTF_8)
                attrOut.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(kb.size).array())
                attrOut.write(kb)
            }
            writeKey("DamageFloat")
            attrOut.write(0x06)
            attrOut.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(99.5f).array())
            writeKey("ClipRect")
            attrOut.write(0x1A)
            attrOut.write(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putFloat(10f).putFloat(20f).putFloat(50f).putFloat(80f).array())
            val ab = attrOut.toByteArray()
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(ab.size).array())
            write(ab)
            writeChunk(out, "PROP", toByteArray())
        }

        // Terrain.SmoothGrid & MaterialColors preserved as ByteArray (0x1D / 0x01 BinaryString)
        val rawGrid = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        propHeader(2, "SmoothGrid", 0x01).apply {
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(rawGrid.size).array())
            write(rawGrid)
            writeChunk(out, "PROP", toByteArray())
        }

        // PRNT chunk: 0 -> -1, 1 -> 0, 2 -> 0
        ByteArrayOutputStream().apply {
            write(0)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(3).array())
            write(writeTransformedInts(intArrayOf(int32ZigZag(0), int32ZigZag(1), int32ZigZag(1))))
            write(writeTransformedInts(intArrayOf(int32ZigZag(-1), int32ZigZag(1), int32ZigZag(0))))
            writeChunk(out, "PRNT", toByteArray())
        }
        writeChunk(out, "END\u0000", ByteArray(0))

        val place = RbxPlaceLoader.load("bin_ext", "Binary Ext", ByteArrayInputStream(out.toByteArray()))
        val part = place.workspace.findFirstChild("Part")!!
        val terrain = place.workspace.findFirstChild("Terrain")!!

        assertEquals(0.45f, part.friction, 0.01f)
        assertEquals(0.8f, part.restitution, 0.01f)
        assertEquals(2.5f, part.density, 0.01f)
        assertEquals(com.example.rbx.model.Vec2(-12f, 34f), part.properties["GridCell"])
        assertEquals(99.5, (part.attributes["DamageFloat"] as Number).toDouble(), 0.01)
        val clipRect = part.attributes["ClipRect"] as com.example.rbx.model.RbxRect
        assertEquals(40f, clipRect.width, 0.01f)
        assertEquals(60f, clipRect.height, 0.01f)
        assertTrue(terrain.properties["SmoothGrid"] is ByteArray)
        assertEquals(5, (terrain.properties["SmoothGrid"] as ByteArray).size)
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
        // High-index platform right under spawn test spot + 10 dynamic blocks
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
        // Avatar should land on top of HighPad (top = Y 10.0) without falling through Floor
        assertTrue("Avatar should rest above HighPad (Y >= 10), was ${physics.avatarPos.y}", physics.avatarPos.y >= 10.0f)
        val dyn0 = place.workspace.findFirstChild("Dyn0")!!
        assertTrue("Dynamic part Dyn0 should settle cleanly on MainFloor", dyn0.cframe.position.y in 0.8f..12.0f)
    }

    @Test
    fun testLuauContextualContinueGenericTypesBudgetTerrainServicesAndInput() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">CompatSuite</string>
                    <ProtectedString name="Source"><![CDATA[
local Players = game:GetService("Players")
local UIS = game:GetService("UserInputService")

-- 1. Contextual `continue` as identifier & table field vs loop control
local continue = 7
local cfg = { continue = 5 }
local oddSum = 0
for i = 1, 5 do
    if i % 2 == 0 then
        continue
    end
    oddSum += i
end
assert(continue + cfg.continue == 12 and oddSum == 9, "contextual continue")

-- 2. Generic function types & variadic pack tails
local function echoFirst<T>(val: T, ...: number): ...string
    return tostring(val)
end
local typedFn: <U>(U) -> ...string = echoFirst
assert(typedFn(42, 1, 2) == "42", "generic type annotation")

-- 3. Multi-coroutine budget isolation (should not trigger script timeout exhaustion)
local doneCount = 0
for w = 1, 20 do
    task.spawn(function()
        local acc = 0
        for j = 1, 2000 do
            acc += 1
        end
        task.wait(0.02)
        doneCount += 1
    end)
end

-- 4. Workspace.Terrain API
local terrain = workspace.Terrain
assert(terrain ~= nil, "Workspace.Terrain should exist")
terrain.WaterColor = Color3.fromRGB(20, 120, 210)
terrain:FillBlock(CFrame.new(30, 2, 0), Vector3.new(6, 4, 6), Enum.Material.Grass)
terrain:FillBall(Vector3.new(40, 4, 0), 3, Enum.Material.Rock)
assert(#terrain:GetChildren() >= 2, "Terrain FillBlock/FillBall should populate terrain cells")

-- 5. All Studio services exist cleanly
local svcs = {
    "GuiService", "TextService", "TextChatService", "Chat", "Teams",
    "TeleportService", "BadgeService", "PolicyService", "LocalizationService",
    "ProximityPromptService", "PhysicsService", "HapticService", "GroupService"
}
for _, sName in ipairs(svcs) do
    assert(game:GetService(sName) ~= nil, "Missing service: " .. sName)
end
assert(UIS:GetPlatform() == "Android", "Platform should be Android")

-- 6. UserInputService events & pressed-key state
local beganKey = ""
local endedKey = ""
local wasDownDuringBegan = false
UIS.InputBegan:Connect(function(inp, gpe)
    if inp.UserInputType == Enum.UserInputType.Keyboard then
        beganKey = inp.KeyCode.Name
        wasDownDuringBegan = UIS:IsKeyDown(Enum.KeyCode.Space)
    end
end)
UIS.InputEnded:Connect(function(inp)
    if inp.UserInputType == Enum.UserInputType.Keyboard then
        endedKey = inp.KeyCode.Name
    end
end)

task.delay(0.1, function()
    local out = Instance.new("StringValue", workspace)
    out.Name = "SuiteOut"
    out.Value = `{doneCount}|{beganKey}|{endedKey}|{tostring(wasDownDuringBegan)}|{tostring(UIS:IsKeyDown(Enum.KeyCode.Space))}`
end)
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("compat_suite", "Compat Suite", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()

        // Drive live UserInputService press & release events + advance coroutines/timers
        runtime.fireUserInput(began = true, keyName = "Space", isTouch = false)
        repeat(4) { runtime.step(0.016f) }
        runtime.fireUserInput(began = false, keyName = "Space", isTouch = false)
        repeat(10) { runtime.step(0.016f) }
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        assertEquals("20|Space|Space|true|false", place.workspace.findFirstChild("SuiteOut")?.valueData)
    }

    @Test
    fun testCompiledLuauBytecodeExecutionAndModuleRequire() {
        // Encode two v4 Luau bytecode blobs:
        // 1) ModuleScript returns { val = 42 } -> LOADN R0=42; RETURN R0, 2
        val modBc = buildBytecodeV4(
            strings = emptyList(),
            insns = intArrayOf(
                encodeAbc(4, 0, 42, 0),    // LOADN R0 = 42
                encodeAbc(22, 0, 2, 0)     // RETURN R0, 1 result (B = 2)
            ),
            constants = emptyList()
        )
        // 2) Main Script: GETGLOBAL R0 = K0 ("_G"); LOADK R1 = K1 (100); ADDK R2 = R1 + K2 (7); SETTABLEKS R2 -> R0[K3 "VmSum"]; RETURN
        val mainBc = buildBytecodeV4(
            strings = listOf("_G", "VmSum"),
            insns = intArrayOf(
                encodeAbc(7, 0, 0, 0), 0,  // GETGLOBAL R0, K0 ("_G")
                encodeAbc(5, 1, 1, 0),     // LOADK R1, K1 (100.0)
                encodeAbc(39, 2, 1, 2),    // ADDK R2, R1, K2 (7.0) -> R2 = 107
                encodeAbc(16, 2, 0, 0), 3, // SETTABLEKS R2, R0, K3 ("VmSum")
                encodeAbc(22, 0, 1, 0)     // RETURN 0
            ),
            constants = listOf(
                Pair(3, 1),        // K0: Str(1 -> "_G")
                Pair(2, 100.0),    // K1: Num(100.0)
                Pair(2, 7.0),      // K2: Num(7.0)
                Pair(3, 2)         // K3: Str(2 -> "VmSum")
            )
        )

        val modDecoded = LuauBytecodeVm.decode(modBc)
        assertNotNull(modDecoded)
        val mainDecoded = LuauBytecodeVm.decode(mainBc)
        assertNotNull(mainDecoded)

        val modB64 = java.util.Base64.getEncoder().encodeToString(modBc)
        val mainB64 = java.util.Base64.getEncoder().encodeToString(mainBc)

        val xml = """
            <roblox version="4">
              <Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties>
                <Item class="ModuleScript">
                  <Properties>
                    <string name="Name">ByteMod</string>
                    <BinaryString name="Bytecode">$modB64</BinaryString>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">ByteMain</string>
                    <BinaryString name="Bytecode">$mainB64</BinaryString>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">BridgeReader</string>
                    <ProtectedString name="Source"><![CDATA[
local modVal = require(workspace:FindFirstChild("ByteMod"))
local out = Instance.new("IntValue", workspace)
out.Name = "BytecodeSum"
out.Value = modVal + (_G.VmSum or 0)
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()
        val place = RbxPlaceLoader.load("bc_vm", "Bytecode VM", ByteArrayInputStream(xml.toByteArray()))

        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()
        runtime.stop()

        assertTrue("Unexpected bytecode VM errors: $errors", errors.isEmpty())
        assertEquals(149.0, (place.workspace.findFirstChild("BytecodeSum")?.valueData as? Number)?.toDouble() ?: -1.0, 0.01)
    }

    @Test
    fun testSmoothVoxelTerrainDecodeManipulateCollideAndRaycast() {
        // Build SmoothGrid "SGVD" chunk (0, 0, 0) with Grass solid slab + Water pool + MaterialColors
        val sgOut = ByteArrayOutputStream()
        sgOut.write("SGVD".toByteArray(StandardCharsets.US_ASCII))
        val hdr = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(1) // chunkCount = 1
        hdr.putInt(0); hdr.putInt(0); hdr.putInt(0) // cx=0, cy=0, cz=0
        hdr.putInt(2) // 2 RLE runs
        sgOut.write(hdr.array())
        // Run 1: 64 Grass cells (ly=0, lz=0..3, lx=0..15)
        sgOut.write(byteArrayOf(1, 255.toByte(), 64))
        // Run 2: 32 Water cells (mat=4 = Water)
        sgOut.write(byteArrayOf(4, 255.toByte(), 32))

        val b64Smooth = java.util.Base64.getEncoder().encodeToString(sgOut.toByteArray())
        val matColors = byteArrayOf(50, 180.toByte(), 60, 210.toByte(), 190.toByte(), 120, 100, 100, 100, 20, 130.toByte(), 220.toByte())
        val b64Colors = java.util.Base64.getEncoder().encodeToString(matColors)

        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Terrain">
                  <Properties>
                    <string name="Name">Terrain</string>
                    <BinaryString name="SmoothGrid">$b64Smooth</BinaryString>
                    <BinaryString name="MaterialColors">$b64Colors</BinaryString>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">TerrainScript</string>
                    <ProtectedString name="Source"><![CDATA[
local t = workspace.Terrain
t:FillBlock(CFrame.new(12, 8, 12), Vector3.new(12, 8, 12), Enum.Material.Rock)
t:FillBall(Vector3.new(32, 8, 12), 6, Enum.Material.Sand)
local mats, occs = t:ReadVoxels(Region3.new(Vector3.new(8, 4, 8), Vector3.new(16, 12, 16)), 4)
assert(mats[1][1][1] ~= nil and occs[1][1][1] >= 0)
t:WriteVoxels(Region3.new(Vector3.new(40, 4, 40), Vector3.new(44, 8, 44)), 4, mats, occs)
local hit = workspace:Raycast(Vector3.new(12, 30, 12), Vector3.new(0, -40, 0))
local out = Instance.new("BoolValue", workspace)
out.Name = "TerrainRayOk"
out.Value = (hit ~= nil and hit.Instance == t and hit.Position.Y > 6)
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("terrain_vox", "Voxel Terrain", ByteArrayInputStream(xml.toByteArray()))
        val engine = place.terrainVoxelEngine
        assertTrue(engine.hasVoxels)
        val chunks = engine.getChunkMeshes()
        assertTrue("Expected Surface Nets terrain chunks", chunks.isNotEmpty())
        assertTrue("Expected solid geometry", chunks.any { it.solidIndices.isNotEmpty() })
        assertTrue("Expected water geometry", chunks.any { it.waterIndices.isNotEmpty() })

        val physics = PhysicsWorld(place)
        val runtime = LuauRuntime(place, physics, { _, _, _ -> })
        runtime.startAllScripts()
        runtime.stop()

        assertEquals(true, place.workspace.findFirstChild("TerrainRayOk")?.valueData)
        // Sphere colliding into rock block at (12, 8, 12) should return upward pushout
        val push = engine.collideSphere(Vec3(12f, 12.2f, 12f), 1.5f)
        assertNotNull(push)
        assertTrue(push!!.y > 0.05f)
    }

    @Test
    fun testFileMeshV6DracoSkinningAndCsgPhysicsHulls() {
        // Build FileMesh version 6.00 with COREMESH (sequential Draco) + SKINNING (2 bones)
        val out = ByteArrayOutputStream()
        out.write("version 6.00\n".toByteArray(StandardCharsets.US_ASCII))

        // Draco sequential mesh payload (4 verts, 2 tris)
        val draco = ByteArrayOutputStream()
        draco.write("DRACO".toByteArray(StandardCharsets.US_ASCII))
        draco.write(byteArrayOf(2, 2, 1, 0, 0, 0)) // major=2, minor=2, triMesh=1, seq=0, flags=0
        draco.write(2) // numFaces = 2
        draco.write(4) // numPoints = 4
        draco.write(0) // SEQUENTIAL_COMPRESSED_INDICES (u8 since <256 verts)
        draco.write(byteArrayOf(0, 1, 2, 0, 2, 3))
        draco.write(1) // numAttrDecoders = 1
        draco.write(0) // attrId=0 (POSITION)
        draco.write(3) // 3 floats
        val posBuf = ByteBuffer.allocate(4 * 12).order(ByteOrder.LITTLE_ENDIAN)
        posBuf.putFloat(0f).putFloat(0f).putFloat(0f)
        posBuf.putFloat(2f).putFloat(0f).putFloat(0f)
        posBuf.putFloat(2f).putFloat(2f).putFloat(0f)
        posBuf.putFloat(0f).putFloat(2f).putFloat(0f)
        draco.write(posBuf.array())

        val coreChunk = ByteArrayOutputStream()
        val dracoBytes = draco.toByteArray()
        val cb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(dracoBytes.size)
        coreChunk.write(cb.array())
        coreChunk.write(dracoBytes)

        fun writeChunkHdr(tag: String, ver: Int, payload: ByteArray) {
            out.write(tag.padEnd(8, '\u0000').toByteArray(StandardCharsets.US_ASCII))
            val h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(ver).putInt(payload.size)
            out.write(h.array())
            out.write(payload)
        }
        writeChunkHdr("COREMESH", 2, coreChunk.toByteArray())

        // SKINNING chunk for 4 verts + 1 bone ("Root")
        val skinChunk = ByteArrayOutputStream()
        skinChunk.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4).array())
        repeat(4) {
            skinChunk.write(byteArrayOf(0, 0, 0, 0, 255.toByte(), 0, 0, 0)) // bone 0, weight 1.0
        }
        skinChunk.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(1).putInt(5).array()) // 1 bone, namesSize=5
        val boneBuf = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN)
        boneBuf.putInt(0) // nameIdx = 0
        boneBuf.putShort(-1) // parentIndex
        boneBuf.putShort(0) // lodParent
        boneBuf.putFloat(0f) // culling
        // Identity rot + zero pos bindPose
        boneBuf.putFloat(1f).putFloat(0f).putFloat(0f)
        boneBuf.putFloat(0f).putFloat(1f).putFloat(0f)
        boneBuf.putFloat(0f).putFloat(0f).putFloat(1f)
        boneBuf.putFloat(0f).putFloat(0f).putFloat(0f)
        skinChunk.write(boneBuf.array())
        skinChunk.write("Root\u0000".toByteArray(StandardCharsets.UTF_8))
        writeChunkHdr("SKINNING", 1, skinChunk.toByteArray())

        val mesh = RobloxMeshDecoder.decodeFileMesh(out.toByteArray())
        assertNotNull(mesh)
        assertNotNull(mesh!!.skinData)
        assertEquals(6, mesh.indices.size)
        assertEquals("Root", mesh.skinData!!.bones[0].name)

        // Apply skeletal skinning with rotated child Bone "Root"
        val meshPart = com.example.rbx.model.RbxInstance("mp", "MeshPart", "RigPart")
        val bone = com.example.rbx.model.RbxInstance("b0", "Bone", "Root")
        bone.cframe = CFrame.fromTranslation(0f, 5f, 0f)
        meshPart.addChild(bone)
        val deformed = DracoAndCsgDecoder.applySkeletalSkinning(mesh, meshPart)
        assertTrue(deformed.boundsMax.y > 6.5f) // translated +5 along Y

        // Build XOR-masked CSGPHS convex hull (box [-1..1]^3)
        val csgRaw = ByteArrayOutputStream()
        csgRaw.write("CSGPHS".toByteArray(StandardCharsets.US_ASCII))
        csgRaw.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array()) // ver=2, hullCount=1
        val hullVerts = arrayOf(
            Vec3(-1f, -1f, -1f), Vec3(1f, -1f, -1f), Vec3(1f, 1f, -1f), Vec3(-1f, 1f, -1f),
            Vec3(-1f, -1f, 1f), Vec3(1f, -1f, 1f), Vec3(1f, 1f, 1f), Vec3(-1f, 1f, 1f)
        )
        val triIdx = intArrayOf(
            0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7,
            0, 1, 5, 0, 5, 4, 2, 3, 7, 2, 7, 6,
            0, 7, 3, 0, 4, 7, 1, 2, 6, 1, 6, 5
        )
        csgRaw.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(hullVerts.size).putInt(triIdx.size).array())
        val hvBuf = ByteBuffer.allocate(hullVerts.size * 12).order(ByteOrder.LITTLE_ENDIAN)
        hullVerts.forEach { v -> hvBuf.putFloat(v.x).putFloat(v.y).putFloat(v.z) }
        csgRaw.write(hvBuf.array())
        val hiBuf = ByteBuffer.allocate(triIdx.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        triIdx.forEach { hiBuf.putInt(it) }
        csgRaw.write(hiBuf.array())

        val xorKey = intArrayOf(
            86, 46, 110, 88, 49, 32, 48, 4, 52, 105, 12, 119, 12, 1, 94, 0,
            26, 96, 55, 105, 29, 82, 43, 7, 79, 36, 89, 101, 83, 4, 122
        )
        val rawBytes = csgRaw.toByteArray()
        val masked = ByteArray(rawBytes.size) { i -> (rawBytes[i].toInt() xor xorKey[i % xorKey.size]).toByte() }
        val hulls = DracoAndCsgDecoder.decodeCsgPhysicsData(masked)
        assertEquals(1, hulls.size)
        val rayHit = DracoAndCsgDecoder.raycastConvexHullsLocal(Vec3(0f, 5f, 0f), Vec3(0f, -1f, 0f), hulls, 20f)
        assertNotNull(rayHit)
        assertEquals(4f, rayHit!!.first, 0.05f)
        val push = DracoAndCsgDecoder.collideSphereWithHullsLocal(Vec3(0f, 1.3f, 0f), 0.6f, hulls)
        assertNotNull(push)
        assertEquals(0.3f, push!!.y, 0.05f)
    }

    @Test
    fun testLuauPreemptiveYieldActorCollisionGroupsGuiTweensOrderedDsAndPlayers() {
        val tempDir = java.nio.file.Files.createTempDirectory("bloxforge_adv_test").toFile()
        try {
            val xml = """
                <roblox version="4">
                  <Item class="Workspace">
                    <Properties><string name="Name">Workspace</string></Properties>
                    <Item class="Part">
                      <Properties>
                        <string name="Name">GhostWall</string>
                        <bool name="Anchored">true</bool>
                        <string name="CollisionGroup">Ghosts</string>
                        <Vector3 name="size"><X>6</X><Y>6</Y><Z>2</Z></Vector3>
                        <CoordinateFrame name="CFrame"><X>0</X><Y>3</Y><Z>-10</Z></CoordinateFrame>
                      </Properties>
                    </Item>
                    <Item class="Part">
                      <Properties>
                        <string name="Name">SolidWall</string>
                        <bool name="Anchored">true</bool>
                        <Vector3 name="size"><X>6</X><Y>6</Y><Z>2</Z></Vector3>
                        <CoordinateFrame name="CFrame"><X>0</X><Y>3</Y><Z>-20</Z></CoordinateFrame>
                      </Properties>
                    </Item>
                    <Item class="Actor">
                      <Properties><string name="Name">WorkerActor</string></Properties>
                      <Item class="Script">
                        <Properties>
                          <string name="Name">ActorScript</string>
                          <ProtectedString name="Source"><![CDATA[
local actor = script.Parent
actor:BindToMessageParallel("Compute", function(val)
    task.synchronize()
    _G.ActorResult = val * 3
end)
                          ]]></ProtectedString>
                        </Properties>
                      </Item>
                    </Item>
                    <Item class="Script">
                      <Properties>
                        <string name="Name">MainSuite</string>
                        <ProtectedString name="Source"><![CDATA[
local PhysicsService = game:GetService("PhysicsService")
local TweenService = game:GetService("TweenService")
local DataStoreService = game:GetService("DataStoreService")
local Players = game:GetService("Players")
local Rep = game:GetService("ReplicatedStorage")

-- 1. Preemptive yielding across infinite loop without wait()
_G.SpinTicks = 0
task.spawn(function()
    while true do
        _G.SpinTicks += 1
    end
end)

-- 2. %bxy and %f[set] Lua patterns
local bal = string.match("fn(a(b)c) end", "%b()")
local frontier = string.match("123abc456", "%f[%a]%a+")

-- 3. CollisionGroup filtering on RaycastParams
PhysicsService:RegisterCollisionGroup("Sensors")
PhysicsService:RegisterCollisionGroup("Ghosts")
PhysicsService:CollisionGroupSetCollidable("Sensors", "Ghosts", false)
local rp = RaycastParams.new()
rp.CollisionGroup = "Sensors"
local rHit = workspace:Raycast(Vector3.new(0, 3, 0), Vector3.new(0, 0, -40), rp)
local rayName = if rHit then rHit.Instance.Name else "NONE"

-- 4. Actor SendMessage
workspace:FindFirstChild("WorkerActor"):SendMessage("Compute", 14)

-- 5. OrderedDataStore GetSortedAsync + Pages
local ods = DataStoreService:GetOrderedDataStore("Ranks")
ods:SetAsync("Alice", 50)
ods:SetAsync("Bob", 120)
ods:SetAsync("Cara", 90)
local pages = ods:GetSortedAsync(false, 2)
local topPage = pages:GetCurrentPage()

-- 6. Virtual Player & RemoteEvent FireAllClients
local bot = Players:CreateVirtualPlayer("Bot2")
local clientPings = 0
local ev = Instance.new("RemoteEvent", Rep)
ev.Name = "Broadcast"
ev.OnClientEvent:Connect(function(msg)
    clientPings += 1
end)
ev:FireAllClients("hi")

-- 7. GUI Tweening (UIStroke + UIScale)
local sg = game:GetService("Players").LocalPlayer:FindFirstChildOfClass("PlayerGui")
local lbl = Instance.new("TextLabel", sg)
local stroke = Instance.new("UIStroke", lbl)
stroke.Thickness = 2
local scale = Instance.new("UIScale", lbl)
scale.Scale = 1
TweenService:Create(stroke, TweenInfo.new(0.1), { Thickness = 6 }):Play()
TweenService:Create(scale, TweenInfo.new(0.1), { Scale = 2 }):Play()

task.delay(0.15, function()
    local out = Instance.new("StringValue", workspace)
    out.Name = "AdvOut"
    out.Value = `{bal}|{frontier}|{rayName}|{_G.ActorResult}|{topPage[1].key}:{topPage[1].value}|{#Players:GetPlayers()}|{clientPings}|{stroke.Thickness >= 5}|{scale.Scale >= 1.9}|{_G.SpinTicks > 0}`
end)
                        ]]></ProtectedString>
                      </Properties>
                    </Item>
                  </Item>
                  <Item class="ReplicatedStorage"><Properties><string name="Name">ReplicatedStorage</string></Properties></Item>
                </roblox>
            """.trimIndent()

            val place = RbxPlaceLoader.load("adv_luau", "Adv Luau", ByteArrayInputStream(xml.toByteArray()))
            val physics = PhysicsWorld(place)
            val errors = mutableListOf<String>()
            val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
                if (lvl == com.example.rbx.engine.ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
            }, dataStoreDir = tempDir)
            runtime.startAllScripts()
            repeat(15) { runtime.step(0.016f) }
            runtime.stop()

            assertTrue("Unexpected errors: $errors", errors.isEmpty())
            assertEquals(
                "(a(b)c)|abc|SolidWall|42|Bob:120|2|1|true|true|true",
                place.workspace.findFirstChild("AdvOut")?.valueData
            )
        } finally {
            tempDir.deleteRecursively()
        }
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

        // Torque should impart positive angular velocity around Y
        assertTrue("Expected positive Y rotVelocity, got ${spinner.rotVelocity}", spinner.rotVelocity.y > 0.2f)
        // Avatar drops past GhostPad since Default vs Ghosts is non-collidable (lands near Y=3.0 on Floor)
        assertTrue("Avatar should pass through GhostPad cleanly, y=${physics.avatarPos.y}", physics.avatarPos.y < 4.5f)
        // BallSocketConstraint pulls BOB from (-10, 15, 0) to pivot (-16, 15, 0) at distance 4.0 from ANCHOR
        val dist = (bob.cframe.position - anchor.cframe.position).length()
        assertTrue("Expected BallSocketConstraint to pull parts to pivot dist 4.0, dist=$dist", dist in 3.8f..4.2f)
    }

    @Test
    fun testRichTextParserAndSurfaceTextureTiling() {
        val annotated = parseRobloxRichText(
            "<b>Bold</b> <font color=\"#FF0000\">Red</font>",
            androidx.compose.ui.graphics.Color.White,
            16f
        )
        assertEquals("Bold Red", annotated.text)
        assertTrue(annotated.spanStyles.size >= 2)

        val xml = """
            <roblox version="4">
              <Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties><string name="Name">TiledPart</string></Properties>
                  <Item class="Texture">
                    <Properties>
                      <string name="Name">BrickTex</string>
                      <Content name="Texture"><url>rbxassetid://555</url></Content>
                      <float name="StudsPerTileU">4.5</float>
                      <float name="StudsPerTileV">3.0</float>
                      <float name="OffsetStudsU">1.2</float>
                      <token name="Face">1</token>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()
        val place = RbxPlaceLoader.load("tex", "Tex Tile", ByteArrayInputStream(xml.toByteArray()))
        val part = place.workspace.findFirstChild("TiledPart")!!
        val texInfo = part.resolveEffectiveSurfaceTexInfo()
        assertNotNull(texInfo)
        assertEquals(4.5f, texInfo!!.studsPerTileU, 0.01f)
        assertEquals(3.0f, texInfo.studsPerTileV, 0.01f)
        assertEquals(1.2f, texInfo.offsetStudsU, 0.01f)
        assertEquals(1, texInfo.faceToken)
    }

    private fun encodeAbc(op: Int, a: Int, b: Int, c: Int): Int =
        (op and 0xFF) or ((a and 0xFF) shl 8) or ((b and 0xFF) shl 16) or ((c and 0xFF) shl 24)

    private fun buildBytecodeV4(
        strings: List<String>,
        insns: IntArray,
        constants: List<Pair<Int, Any?>>
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeVarInt(v: Int) {
            var n = v
            while (true) {
                if ((n and 0x7F.inv()) == 0) {
                    out.write(n)
                    return
                }
                out.write((n and 0x7F) or 0x80)
                n = n ushr 7
            }
        }
        out.write(4) // version 4
        out.write(1) // typesVersion 1
        writeVarInt(strings.size)
        for (s in strings) {
            val sb = s.toByteArray(StandardCharsets.UTF_8)
            writeVarInt(sb.size)
            out.write(sb)
        }
        writeVarInt(1) // 1 proto
        out.write(16) // maxStack
        out.write(0) // numParams
        out.write(0) // numUpvals
        out.write(0) // isVararg
        out.write(0) // flags
        writeVarInt(0) // typeSize
        writeVarInt(insns.size)
        val ib = ByteBuffer.allocate(insns.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        insns.forEach { ib.putInt(it) }
        out.write(ib.array())
        writeVarInt(constants.size)
        for ((tag, value) in constants) {
            out.write(tag)
            when (tag) {
                2 -> out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble((value as Number).toDouble()).array())
                3 -> writeVarInt(value as Int)
            }
        }
        writeVarInt(0) // childProtos
        out.write(0) // debugInfo absent
        out.write(0) // lineInfo absent
        writeVarInt(0) // mainProtoId = 0
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, name: String, payload: ByteArray) {
        out.write(name.toByteArray(StandardCharsets.US_ASCII))
        val b = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0) // compressedLen = 0 (raw)
        b.putInt(payload.size)
        b.putInt(0)
        out.write(b.array())
        out.write(payload)
    }
}
