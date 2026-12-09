package com.example

import android.content.ContextWrapper
import com.example.rbx.engine.ConsoleEntry
import com.example.rbx.engine.LuauBytecodeVm
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import kotlin.math.abs

class Phase2ScriptsTest {

    private fun resolvePlaceFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/places/$name"),
            File("app/src/main/assets/places/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Could not find bundled place '$name' in ${candidates.map { it.absolutePath }}")
    }

    private fun testAssetContext(): Pair<File, ContextWrapper> {
        val dir = kotlin.io.path.createTempDirectory("bloxforge_phase2_test").toFile().apply {
            deleteOnExit()
        }
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
        }
        return dir to ctx
    }

    private fun runXmlPlace(
        xml: String,
        steps: Int = 3,
        dt: Float = 0.016f,
        assetManager: RbxAssetManager? = null,
        onChat: (String, String) -> Unit = { _, _ -> },
        transformPlace: (com.example.rbx.model.RbxPlace) -> com.example.rbx.model.RbxPlace = { it }
    ): Triple<List<Triple<ConsoleEntry.Level, String, String>>, LuauRuntime, PhysicsWorld> {
        val loaded = RbxPlaceLoader.load("p2_test", "Phase2 Test", ByteArrayInputStream(xml.toByteArray()))
        val place = transformPlace(loaded)
        val physics = PhysicsWorld(place)
        val logs = mutableListOf<Triple<ConsoleEntry.Level, String, String>>()
        val runtime = LuauRuntime(
            place = place,
            physics = physics,
            onConsoleLog = { lvl, src, msg -> logs.add(Triple(lvl, src, msg)) },
            assetManager = assetManager,
            onChatPosted = onChat
        )
        runtime.startAllScripts()
        repeat(steps) {
            physics.step(dt, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
            runtime.step(dt)
        }
        return Triple(logs, runtime, physics)
    }

    // -------------------------------------------------------------------------
    // Phase 2.5: Legacy Joints, Body Movers, Explosion, BindableFunction
    // -------------------------------------------------------------------------

    @Test
    fun `legacy joints ManualWeld Glue Snap preserve relative offsets and Rotate drives angle`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
            </roblox>
        """.trimIndent()
        val place = RbxPlaceLoader.load("joints", "Joints", ByteArrayInputStream(xml.toByteArray()))
        val ws = place.workspace

        val anchor = RbxInstance("P_ANCHOR", "Part", "AnchorPart").apply {
            anchored = true
            size = Vec3(4f, 4f, 4f)
            cframe = CFrame.fromTranslation(10f, 20f, 0f)
        }
        val manualChild = RbxInstance("P_MANUAL", "Part", "ManualChild").apply {
            anchored = false
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(0f, 0f, 0f)
        }
        val glueChild = RbxInstance("P_GLUE", "Part", "GlueChild").apply {
            anchored = false
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(0f, 0f, 0f)
        }
        val snapChild = RbxInstance("P_SNAP", "Part", "SnapChild").apply {
            anchored = false
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(0f, 0f, 0f)
        }
        val rotateAnchor = RbxInstance("P_ROT_ANCHOR", "Part", "RotateAnchor").apply {
            anchored = true
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(30f, 20f, 0f)
        }
        val rotateChild = RbxInstance("P_ROTATE", "Part", "RotateChild").apply {
            anchored = false
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(30f, 20f, 0f)
        }

        val mw = RbxInstance("J_MW", "ManualWeld", "ManualWeld").apply {
            part0 = anchor; part1 = manualChild
            c0 = CFrame.fromTranslation(3f, 0f, 0f)
        }
        val glue = RbxInstance("J_GLUE", "Glue", "Glue").apply {
            part0 = anchor; part1 = glueChild
            c0 = CFrame.fromTranslation(0f, 4f, 0f)
        }
        val snap = RbxInstance("J_SNAP", "Snap", "Snap").apply {
            part0 = anchor; part1 = snapChild
            c0 = CFrame.fromTranslation(0f, 0f, -5f)
        }
        val rotate = RbxInstance("J_ROT", "Rotate", "Rotate").apply {
            part0 = rotateAnchor; part1 = rotateChild
            c0 = CFrame.fromTranslation(4f, 0f, 0f)
            desiredAngle = 1.0f
            maxVelocity = 0.5f
        }

        listOf(anchor, manualChild, glueChild, snapChild, rotateAnchor, rotateChild, mw, glue, snap, rotate).forEach {
            ws.addChild(it)
        }
        place.allParts.addAll(listOf(anchor, manualChild, glueChild, snapChild, rotateAnchor, rotateChild))
        place.constraints.addAll(listOf(mw, glue, snap, rotate))

        val physics = PhysicsWorld(place)
        repeat(6) {
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }

        assertEquals(13f, manualChild.cframe.position.x, 0.05f)
        assertEquals(20f, manualChild.cframe.position.y, 0.05f)
        assertEquals(24f, glueChild.cframe.position.y, 0.05f)
        assertEquals(-5f, snapChild.cframe.position.z, 0.05f)
        assertTrue("Rotate currentAngle should advance toward desiredAngle", rotate.currentAngle > 0.2f)
        assertEquals(34f, rotateChild.cframe.position.x, 0.05f)
    }

    @Test
    fun `body movers BodyPosition BodyGyro BodyAngularVelocity drive part motion and rotation`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
            </roblox>
        """.trimIndent()
        val place = RbxPlaceLoader.load("movers", "Movers", ByteArrayInputStream(xml.toByteArray()))
        val ws = place.workspace

        val posPart = RbxInstance("P_POS", "Part", "PosPart").apply {
            anchored = false
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(0f, 50f, 0f)
        }
        val bodyPos = RbxInstance("BP", "BodyPosition", "BodyPosition").apply {
            moverTargetPos = Vec3(20f, 50f, 0f)
            maxForce = Vec3(1e6f, 1e6f, 1e6f)
            springStiffness = 5000f
            springDamping = 200f
        }
        posPart.addChild(bodyPos)

        val spinPart = RbxInstance("P_SPIN", "Part", "SpinPart").apply {
            anchored = false
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(0f, 50f, 10f)
        }
        val bodyAngVel = RbxInstance("BAV", "BodyAngularVelocity", "BodyAngularVelocity").apply {
            angularVelocityVec = Vec3(0f, 8f, 0f)
            maxForce = Vec3(1e5f, 1e5f, 1e5f)
            springStiffness = 2500f
        }
        spinPart.addChild(bodyAngVel)

        val gyroPart = RbxInstance("P_GYRO", "Part", "GyroPart").apply {
            anchored = false
            size = Vec3(2f, 2f, 2f)
            cframe = CFrame.fromTranslation(10f, 50f, 10f)
        }
        val bodyGyro = RbxInstance("BG", "BodyGyro", "BodyGyro").apply {
            moverTargetCFrame = CFrame.fromAnglesXYZ(0f, 1.2f, 0f)
            maxForce = Vec3(4e5f, 4e5f, 4e5f)
            springStiffness = 6000f
            springDamping = 500f
        }
        gyroPart.addChild(bodyGyro)

        listOf(posPart, spinPart, gyroPart).forEach { ws.addChild(it); place.allParts.add(it) }
        place.constraints.addAll(listOf(bodyPos, bodyAngVel, bodyGyro))

        val physics = PhysicsWorld(place)
        repeat(15) {
            physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
        }

        assertTrue("BodyPosition should pull part along +X (was ${posPart.cframe.position.x})", posPart.cframe.position.x > 5f)
        assertTrue("BodyAngularVelocity should induce +Y rotVelocity (was ${spinPart.rotVelocity.y})", spinPart.rotVelocity.y > 2f)
        val (_, gyroYaw, _) = gyroPart.cframe.toEulerAnglesXYZ()
        assertTrue("BodyGyro should rotate part toward target yaw (was $gyroYaw)", abs(gyroYaw) > 0.5f)
    }

    @Test
    fun `explosion applies impulse breaks joints and fires Hit while BindableFunction returns invoke result`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties>
                    <string name="Name">TargetBrick</string>
                    <bool name="Anchored">false</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>4</X><Y>10</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part">
                  <Properties>
                    <string name="Name">AnchorBrick</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>10</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">ExplosionAndBindable</string>
                    <ProtectedString name="Source"><![CDATA[
local bf = Instance.new("BindableFunction")
bf.OnInvoke = function(a, b)
    return a * 10 + b
end
local r1 = bf:Invoke(3, 4)
bf.OnInvoke = nil
local r2 = bf:Invoke(3, 4)
print("BF_RES=" .. tostring(r1) .. ":" .. tostring(r2))

local hitSeen = 0
local exp = Instance.new("Explosion")
exp.Position = Vector3.new(0, 10, 0)
exp.BlastRadius = 20
exp.BlastPressure = 500000
exp.Hit:Connect(function(part, dist)
    if part and part.Name == "TargetBrick" then
        hitSeen = hitSeen + 1
    end
end)
exp.Parent = workspace
print("EXP_HITS=" .. tostring(hitSeen))
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val (logs, runtime, _) = runXmlPlace(xml, steps = 2) { place ->
            val target = place.allParts.first { it.name == "TargetBrick" }
            val anchor = place.allParts.first { it.name == "AnchorBrick" }
            val snap = RbxInstance("W_EX", "Snap", "Snap").apply { part0 = anchor; part1 = target }
            place.workspace.addChild(snap)
            place.constraints.add(snap)
            place
        }
        val targetPart = runtime.place.allParts.first { it.name == "TargetBrick" }
        val constraintsLeft = runtime.place.constraints.size
        runtime.stop()

        val prints = logs.filter { it.first == ConsoleEntry.Level.INFO }.map { it.third }
        assertTrue("Expected BindableFunction outputs: $prints", prints.any { it == "BF_RES=34:nil" })
        assertTrue("Expected Explosion.Hit to fire for TargetBrick: $prints", prints.any { it == "EXP_HITS=1" })
        assertTrue("Expected explosion velocity impulse on TargetBrick (was ${targetPart.velocity})", targetPart.velocity.length() > 1f)
        assertEquals("Expected explosion to break Snap joint inside BlastRadius", 0, constraintsLeft)
    }

    // -------------------------------------------------------------------------
    // Phase 2.1: Unknown Services, InsertService, KeyframeSequenceProvider, Gui/Settings
    // -------------------------------------------------------------------------

    @Test
    fun `known stub services InsertService KeyframeSequenceProvider StarterGui and UserSettings work cleanly`() {
        val (dir, ctx) = testAssetContext()
        val localDir = File(dir, "local_assets").apply { mkdirs() }
        val cachedRbxmx = """
            <roblox version="4">
              <Item class="Part">
                <Properties>
                  <string name="Name">LoadedCrate</string>
                  <bool name="Anchored">true</bool>
                  <Vector3 name="size"><X>3</X><Y>3</Y><Z>3</Z></Vector3>
                </Properties>
              </Item>
            </roblox>
        """.trimIndent()
        File(localDir, "987654.rbxmx").writeText(cachedRbxmx)
        val assetManager = RbxAssetManager(ctx)

        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">ApiProbe</string>
                    <ProtectedString name="Source"><![CDATA[
local msgSvc = game:GetService("MessagingService")
local sub1 = msgSvc:SubscribeAsync("topic", function() end)
local sub2 = msgSvc:SubscribeAsync("topic", function() end)
local bogus = game:GetService("TotallyBogusSvc999")
print("SVC=" .. tostring(msgSvc ~= nil) .. ":" .. tostring(bogus == nil))

local inserted = game:GetService("InsertService"):LoadAsset(987654)
local crate = inserted:FindFirstChild("LoadedCrate")
print("INSERT=" .. tostring(inserted.ClassName) .. ":" .. tostring(crate ~= nil and crate.Name))

local kfSeq = Instance.new("KeyframeSequence")
kfSeq.Name = "WaveAnim"
local ksp = game:GetService("KeyframeSequenceProvider")
local uri = ksp:RegisterKeyframeSequence(kfSeq)
print("KSP_URI=" .. tostring(uri))

local sg = game:GetService("StarterGui")
sg:SetCoreGuiEnabled(Enum.CoreGuiType.Backpack, false)
local bpEnabled = sg:GetCoreGuiEnabled(Enum.CoreGuiType.Backpack)
sg:SetCore("ChatMakeSystemMessage", { Text = "Welcome!" })
print("SG=" .. tostring(bpEnabled) .. ":" .. tostring(sg:GetCore("TopbarEnabled")))

local ts = game:GetService("TeleportService")
local code = ts:ReserveServer(12345)
local plrs = game:GetService("Players")
local uid = plrs:GetUserIdFromNameAsync("Builder")
local uname = plrs:GetNameFromUserIdAsync(uid)
local friends = plrs:GetFriendsAsync(uid)
print("PLR=" .. tostring(type(code) == "string") .. ":" .. tostring(uid) .. ":" .. tostring(uname) .. ":" .. tostring(friends.IsFinished))

local ugs = UserSettings():GetService("UserGameSettings")
print("UGS=" .. tostring(ugs.MouseSensitivity) .. ":" .. tostring(ugs.TouchMovementMode.Name))
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val chats = mutableListOf<Pair<String, String>>()
        val (logs, runtime, _) = runXmlPlace(
            xml = xml,
            steps = 2,
            assetManager = assetManager,
            onChat = { sender, msg -> chats.add(sender to msg) }
        )
        val registeredCount = runtime.animationEngine.registeredKeyframeSequences.size
        val report = runtime.getUnimplementedApiReport()
        runtime.stop()
        assetManager.release()

        val prints = logs.filter { it.first == ConsoleEntry.Level.INFO }.map { it.third }
        assertTrue("Expected SVC output: $prints", prints.any { it == "SVC=true:true" })
        assertTrue("Expected InsertService decoded child: $prints", prints.any { it == "INSERT=Model:LoadedCrate" })
        assertTrue("Expected KSP URI output: $prints", prints.any { it.startsWith("KSP_URI=rbxassetid://kfseq_") })
        assertEquals("Expected KeyframeSequence registered in AnimationEngine", 1, registeredCount)
        assertTrue("Expected StarterGui state output: $prints", prints.any { it == "SG=false:true" })
        assertTrue("Expected ChatMakeSystemMessage to post chat: $chats", chats.any { it.second == "Welcome!" })
        assertTrue("Expected Players/TeleportService output: $prints", prints.any { it == "PLR=true:1:Builder:true" })
        assertTrue("Expected UserGameSettings output: $prints", prints.any { it == "UGS=1:Thumbstick" })
        assertTrue(
            "Expected MessagingService.SubscribeAsync logged in unimplemented report (was $report)",
            report.any { it.apiKey == "MessagingService.SubscribeAsync" && it.count == 2 }
        )
    }

    // -------------------------------------------------------------------------
    // Phase 2.2: Server / Client Script Split & Remotes
    // -------------------------------------------------------------------------

    @Test
    fun `server and client scripts have isolated RunService _G shared ModuleScript cache LocalPlayer ServerStorage and Remotes`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="RemoteEvent">
                  <Properties><string name="Name">PingEvent</string></Properties>
                </Item>
                <Item class="RemoteFunction">
                  <Properties><string name="Name">DoubleFunc</string></Properties>
                </Item>
              </Item>
              <Item class="ReplicatedStorage">
                <Properties><string name="Name">ReplicatedStorage</string></Properties>
                <Item class="ModuleScript">
                  <Properties>
                    <string name="Name">CounterMod</string>
                    <ProtectedString name="Source"><![CDATA[
return { count = 0 }
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="ServerStorage">
                <Properties><string name="Name">ServerStorage</string></Properties>
                <Item class="StringValue">
                  <Properties>
                    <string name="Name">SecretVal</string>
                    <string name="Value">TopSecret</string>
                  </Properties>
                </Item>
              </Item>
              <Item class="ReplicatedFirst">
                <Properties><string name="Name">ReplicatedFirst</string></Properties>
                <Item class="LocalScript">
                  <Properties>
                    <string name="Name">FirstClient</string>
                    <ProtectedString name="Source"><![CDATA[
table.insert(_G.orderLog or {}, "FirstClient")
print("ORDER_FIRST")
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">ServerMain</string>
                    <ProtectedString name="Source"><![CDATA[
print("ORDER_SERVER")
local rs = game:GetService("RunService")
local plrs = game:GetService("Players")
_G.tag = "SERVER_VAL"
shared.sval = "S_SHARED"
local mod = require(game.ReplicatedStorage.CounterMod)
mod.count = 42
local ss = game:GetService("ServerStorage")
local secret = ss:FindFirstChild("SecretVal")
print("SRV=" .. tostring(rs:IsServer()) .. ":" .. tostring(rs:IsClient()) .. ":" .. tostring(plrs.LocalPlayer == nil) .. ":" .. tostring(secret ~= nil and secret.Value))

local ev = workspace.PingEvent
local payloadLog = ""
ev.OnServerEvent:Connect(function(plr, tbl)
    payloadLog = plr.Name .. ":" .. tostring(tbl.x)
end)
workspace.DoubleFunc.OnServerInvoke = function(plr, n)
    return n * 2
end
task.wait(0.05)
print("SRV_GOT=" .. payloadLog .. ":MOD=" .. tostring(mod.count))
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterPlayer">
                <Properties><string name="Name">StarterPlayer</string></Properties>
                <Item class="StarterPlayerScripts">
                  <Properties><string name="Name">StarterPlayerScripts</string></Properties>
                  <Item class="LocalScript">
                    <Properties>
                      <string name="Name">ClientMain</string>
                      <ProtectedString name="Source"><![CDATA[
local rs = game:GetService("RunService")
local plrs = game:GetService("Players")
local gWasNil = (_G.tag == nil and shared.sval == nil)
_G.tag = "CLIENT_VAL"
local mod = require(game.ReplicatedStorage.CounterMod)
mod.count = mod.count + 1
local ssDirect = game.ServerStorage
local ssSvc = game:GetService("ServerStorage")
print("CLI=" .. tostring(rs:IsServer()) .. ":" .. tostring(rs:IsClient()) .. ":" .. tostring(plrs.LocalPlayer ~= nil) .. ":GNIL=" .. tostring(gWasNil) .. ":MOD=" .. tostring(mod.count) .. ":SS=" .. tostring(ssDirect == nil and ssSvc == nil))

local data = { x = 7 }
workspace.PingEvent:FireServer(data)
data.x = 999
local doubled = workspace.DoubleFunc:InvokeServer(21)
print("CLI_RPC=" .. tostring(doubled))
]]></ProtectedString>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val (logs, runtime, _) = runXmlPlace(xml, steps = 8, dt = 0.016f)
        runtime.stop()

        val prints = logs.filter { it.first == ConsoleEntry.Level.INFO }.map { it.third }
        val errors = logs.filter { it.first == ConsoleEntry.Level.ERROR }.map { it.third }

        assertTrue("Expected ORDER_FIRST before ORDER_SERVER: $prints", prints.indexOf("ORDER_FIRST") in 0 until prints.indexOf("ORDER_SERVER"))
        assertTrue("Expected server environment check: $prints", prints.any { it == "SRV=true:false:true:TopSecret" })
        assertTrue("Expected client environment check (isolated _G/mod & nil ServerStorage): $prints", prints.any { it == "CLI=false:true:true:GNIL=true:MOD=1:SS=true" })
        assertTrue("Expected deep-copied FireServer delivery before client mutation (x=7): $prints", prints.any { it == "SRV_GOT=Builder:7:MOD=42" })
        assertTrue("Expected InvokeServer result 42: $prints", prints.any { it == "CLI_RPC=42" })
        assertTrue("Expected ERROR logged when client accesses ServerStorage: $errors", errors.any { it.contains("ServerStorage") })
    }

    // -------------------------------------------------------------------------
    // Phase 2.3: AST Interpreter Optimizations, Closures, Repeat..Until, Tight Loops
    // -------------------------------------------------------------------------

    @Test
    fun `fast AST locals preserve closures repeat-until scope self recursion compound assign and tight 20k loop`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">AstBench</string>
                    <ProtectedString name="Source"><![CDATA[
local funcs = {}
for i = 1, 4 do
    funcs[i] = function()
        return i * 10
    end
end
local cSum = funcs[1]() + funcs[2]() + funcs[3]() + funcs[4]()

local n = 0
local out = ""
repeat
    local tag = "k" .. tostring(n)
    n += 1
    out ..= tag
until tag == "k2"

local function fact(k)
    if k <= 1 then return 1 end
    return k * fact(k - 1)
end

local x = 10
do
    local x = 99
    x *= 2
    print("SHADOW=" .. tostring(x))
end

local acc = 0
for i = 1, 20000 do
    acc += 1
end
print("AST=" .. tostring(cSum) .. ":" .. out .. ":" .. tostring(fact(5)) .. ":" .. tostring(x) .. ":" .. tostring(acc))
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        // Step only 1 frame so tight 20,000-iteration loop must finish synchronously without yielding across frames
        val (logs, runtime, _) = runXmlPlace(xml, steps = 1)
        runtime.stop()

        val prints = logs.filter { it.first == ConsoleEntry.Level.INFO }.map { it.third }
        assertTrue("Expected shadow compound *= output: $prints", prints.any { it == "SHADOW=198" })
        assertTrue("Expected closures/repeat-until/fact/tight-20k output in 1 frame: $prints", prints.any { it == "AST=100:k0k1k2:120:10:20000" })
    }

    // -------------------------------------------------------------------------
    // Phase 2.4: Bytecode VM Coverage & Bundled Map Script Coverage
    // -------------------------------------------------------------------------

    private class BytecodeBuilder {
        private val strings = mutableListOf<String>()
        private val stringIdx = mutableMapOf<String, Int>()
        private val protos = mutableListOf<ByteArray>()

        fun intern(s: String): Int {
            return stringIdx.getOrPut(s) {
                strings.add(s)
                strings.size // 1-based in Luau bytecode
            }
        }

        fun addProto(
            maxStack: Int,
            numParams: Int = 0,
            numUpvals: Int = 0,
            isVararg: Boolean = false,
            code: IntArray,
            constants: List<Any?> = emptyList(),
            childProtos: IntArray = IntArray(0)
        ): Int {
            val out = ByteArrayOutputStream()
            out.write(maxStack)
            out.write(numParams)
            out.write(numUpvals)
            out.write(if (isVararg) 1 else 0)
            out.write(0) // flags (version >= 4)
            writeVarInt(out, 0) // typeSize
            writeVarInt(out, code.size)
            val bb = ByteBuffer.allocate(code.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (insn in code) bb.putInt(insn)
            out.write(bb.array())

            writeVarInt(out, constants.size)
            for (k in constants) {
                when (k) {
                    null -> out.write(0)
                    is Boolean -> { out.write(1); out.write(if (k) 1 else 0) }
                    is Number -> {
                        out.write(2)
                        val kb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(k.toDouble())
                        out.write(kb.array())
                    }
                    is String -> {
                        out.write(3)
                        writeVarInt(out, intern(k))
                    }
                    else -> out.write(0)
                }
            }

            writeVarInt(out, childProtos.size)
            for (cp in childProtos) writeVarInt(out, cp)
            writeVarInt(out, 1) // linedefined
            writeVarInt(out, 0) // debugname
            out.write(0) // hasLineInfo
            out.write(0) // hasDebugInfo

            val id = protos.size
            protos.add(out.toByteArray())
            return id
        }

        fun build(mainProtoId: Int): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(5) // version 5
            out.write(0) // typesVersion 0
            writeVarInt(out, strings.size)
            for (s in strings) {
                val b = s.toByteArray(StandardCharsets.UTF_8)
                writeVarInt(out, b.size)
                out.write(b)
            }
            writeVarInt(out, protos.size)
            for (p in protos) out.write(p)
            writeVarInt(out, mainProtoId)
            return out.toByteArray()
        }

        private fun writeVarInt(out: ByteArrayOutputStream, value: Int) {
            var v = value
            while (true) {
                val b = v and 0x7F
                v = v ushr 7
                if (v == 0) {
                    out.write(b)
                    break
                } else {
                    out.write(b or 0x80)
                }
            }
        }
    }

    private fun abc(op: Int, a: Int, b: Int, c: Int): Int =
        (op and 0xFF) or ((a and 0xFF) shl 8) or ((b and 0xFF) shl 16) or ((c and 0xFF) shl 24)

    private fun ad(op: Int, a: Int, d: Int): Int =
        (op and 0xFF) or ((a and 0xFF) shl 8) or ((d and 0xFFFF) shl 16)

    @Test
    fun `bytecode VM supports all 0-83 opcodes executes closures FORNLOOP FORGLOOP and ModuleScripts`() {
        assertEquals((0..83).toSet(), LuauBytecodeVm.SUPPORTED_OPCODES)

        // Build bytecode ModuleScript exporting { factor = 3, mul = fn(x) -> x * 3 }
        // Proto 0: fn(x): R1 = x * 3.0; RETURN R1
        val modBuilder = BytecodeBuilder()
        val mulFnProto = modBuilder.addProto(
            maxStack = 4,
            numParams = 1,
            code = intArrayOf(
                abc(41, 1, 0, 0), // MULK R1 = R0 * K0 (3.0)
                abc(22, 1, 2, 0)  // RETURN R1 (1 value)
            ),
            constants = listOf(3.0)
        )
        // Main proto: R0 = {}; R1 = closure(0); R0["mul"] = R1; RETURN R0
        val modMainProto = modBuilder.addProto(
            maxStack = 4,
            code = intArrayOf(
                abc(53, 0, 0, 0), 0,          // NEWTABLE R0 (+ aux 0)
                ad(19, 1, 0),                 // NEWCLOSURE R1 = childProto[0]
                ad(16, 1, 0), 0,              // SETTABLEKS R0[K0] = R1 (+ aux 0="mul")
                abc(22, 0, 2, 0)              // RETURN R0
            ),
            constants = listOf("mul"),
            childProtos = intArrayOf(mulFnProto)
        )
        val modBytecode = modBuilder.build(modMainProto)

        // Build main bytecode Script testing:
        // - GETIMPORT (print, pairs)
        // - NEWCLOSURE + CAPTURE(val) + GETUPVAL + SETUPVAL incrementing counter
        // - FORNPREP / FORNLOOP summing 1..5 -> 15
        // - FORGPREP / FORGLOOP iterating pairs({a=10, b=20}) summing values -> 30 (and terminating cleanly!)
        // - JUMPXEQKN
        val mainBuilder = BytecodeBuilder()
        // Child proto 0: closure() capturing upval[0], adds 5, stores back, returns updated val
        val bumpProto = mainBuilder.addProto(
            maxStack = 4,
            numUpvals = 1,
            code = intArrayOf(
                abc(9, 0, 0, 0),  // GETUPVAL R0 = U0
                abc(39, 0, 0, 0), // ADDK R0 = R0 + K0 (5.0)
                abc(10, 0, 0, 0), // SETUPVAL U0 = R0
                abc(22, 0, 2, 0)  // RETURN R0
            ),
            constants = listOf(5.0)
        )
        // Constants for main:
        // K0="print", K1="pairs", K2="a", K3="b", K4=5.0, K5=10.0, K6=20.0, K7="VM_OK:", K8="VM_FAIL"
        val mainCode = intArrayOf(
            // Upval slot R0 = 10
            ad(4, 0, 10),                                // 0: LOADN R0 = 10
            // R1 = closure(childProto[0]), CAPTURE ref R0
            ad(19, 1, 0),                                // 1: NEWCLOSURE R1 = child[0]
            abc(70, 1, 0, 0),                            // 2: CAPTURE type=1(REF), slot=R0
            // Call R1() -> R2 = 15
            abc(6, 2, 1, 0),                             // 3: MOVE R2 = R1
            abc(21, 2, 1, 2),                            // 4: CALL R2(0 args, 1 ret) -> R2=15

            // Numeric for i = 1, 5, 1: R3=limit(5), R4=step(1), R5=idx(1), R6=sum(0)
            ad(4, 6, 0),                                 // 5: LOADN R6 = 0
            ad(4, 3, 5),                                 // 6: LOADN R3 = 5
            ad(4, 4, 1),                                 // 7: LOADN R4 = 1
            ad(4, 5, 1),                                 // 8: LOADN R5 = 1
            ad(56, 3, 2),                                // 9: FORNPREP R3 (+2 -> skip to 12 if empty)
            abc(33, 6, 6, 5),                            // 10: ADD R6 = R6 + R5
            ad(57, 3, -2),                               // 11: FORNLOOP R3 (-2 -> jump back to 10)
            // After numeric loop: R6 == 15

            // Build table R7 = { a=10, b=20 }
            abc(53, 7, 0, 0), 0,                         // 12..13: NEWTABLE R7 (+ aux)
            ad(5, 8, 5),                                 // 14: LOADK R8 = 10.0
            ad(16, 8, 7), 2,                             // 15..16: SETTABLEKS R7["a"] = R8
            ad(5, 8, 6),                                 // 17: LOADK R8 = 20.0
            ad(16, 8, 7), 3,                             // 18..19: SETTABLEKS R7["b"] = R8

            // Generic for k, v in pairs(R7) do R8 += v end
            // R9..R11 = pairs(R7) (gen, state, ctrl); R12=k, R13=v
            ad(4, 8, 0),                                 // 20: LOADN R8 = 0
            ad(12, 9, 0), (1 shl 30) or (1 shl 20),      // 21..22: GETIMPORT R9 = pairs
            abc(6, 10, 7, 0),                            // 23: MOVE R10 = R7
            abc(21, 9, 2, 4),                            // 24: CALL R9(1 arg, 3 rets -> R9,R10,R11)
            ad(76, 9, 1),                                // 25: FORGPREP R9 (d=+1 -> jump to 27)
            abc(33, 8, 8, 13),                           // 26: ADD R8 = R8 + R13
            ad(58, 9, -2), 2,                            // 27..28: FORGLOOP R9 (d=-2 -> 26; exit skips aux to 29)

            // Total R14 = R2 (15) + R6 (15) + R8 (30) = 60
            abc(33, 14, 2, 6),                           // 29: ADD R14 = R2 + R6
            abc(33, 14, 14, 8),                          // 30: ADD R14 = R14 + R8

            // JUMPXEQKN R14 == 60.0 -> if NOT equal (notch=1, kIdx=9 -> 60.0), skip to fail
            ad(79, 14, 4), ((1 shl 31) or 9),            // 31..32: JUMPXEQKN (d=+4 -> jump to 36)
            ad(12, 15, 0), (1 shl 30) or (0 shl 20),     // 33..34: GETIMPORT R15 = print
            ad(5, 16, 7),                                // 35: LOADK R16 = "VM_OK:"
            abc(49, 16, 16, 14),                         // 36 -> wait: let's fix jump offset!
            abc(21, 15, 2, 1),                           // 37: CALL R15(1 arg)
            abc(22, 0, 1, 0)                             // 38: RETURN
        )
        // Clean up jump target cleanly: replace indices 31..38 cleanly with no off-by-one:
        val finalMainCode = mainCode.dropLast(8).toIntArray() + intArrayOf(
            // 31..32: JUMPXEQKN R14 == K9 (60.0): if true (notch=0), jump d=+4 -> 31+1+4 = 36 (pass path)
            ad(79, 14, 4), 9,                            // 31..32: if R14 == 60 -> jump to 36
            // Fail path (33..35):
            ad(12, 15, 0), (1 shl 30) or (0 shl 20),     // 33..34: GETIMPORT R15 = print
            ad(5, 16, 8),                                // 35: LOADK R16 = "VM_FAIL"
            // Pass check skips to 36 -> CALL/RETURN:
            ad(23, 0, 3),                                // 36? Wait: if fail hits 36 we don't want it skipped!
            // Instead let's keep 2 separate small paths:
            abc(22, 0, 1, 0)
        )
        // Even cleaner: compute R14 and print K7 + tostring / CONCAT directly, plus use JUMPXEQKN explicitly!
        val cleanCode = mainCode.dropLast(8).toIntArray() + intArrayOf(
            // 31..32: if R14 == 60 (K9), jump over R14=0 penalty at 33! (d=+2 -> 31+1+2 = 34)
            ad(79, 14, 2), 9,                            // 31..32
            ad(4, 14, 0),                                // 33: LOADN R14 = 0 (only if check failed)
            // 34: print(K7) and print("VM_SUM=" .. R14) — let's CONCAT K7 ("VM_OK:") and R14 (60 -> "60")
            ad(12, 15, 0), (1 shl 30) or (0 shl 20),     // 34..35: GETIMPORT R15 = print
            ad(5, 16, 7),                                // 36: LOADK R16 = "VM_OK:"
            abc(6, 17, 14, 0),                           // 37: MOVE R17 = R14
            abc(49, 16, 16, 17),                         // 38: CONCAT R16 = R16..R17
            abc(21, 15, 2, 1),                           // 39: CALL R15(R16)
            abc(22, 0, 1, 0)                             // 40: RETURN
        )

        val mainProtoId = mainBuilder.addProto(
            maxStack = 20,
            code = cleanCode,
            constants = listOf("print", "pairs", "a", "b", 5.0, 10.0, 20.0, "VM_OK:", "VM_FAIL", 60.0),
            childProtos = intArrayOf(bumpProto)
        )
        val mainBytecode = mainBuilder.build(mainProtoId)

        val decodedMain = LuauBytecodeVm.decode(mainBytecode)
        assertNotNull("Expected valid v5 bytecode decode", decodedMain)
        val usedOps = LuauBytecodeVm.collectUsedOpcodes(decodedMain!!)
        assertTrue("Expected used opcodes to be subset of SUPPORTED_OPCODES", LuauBytecodeVm.SUPPORTED_OPCODES.containsAll(usedOps))
        assertTrue("Expected FORGLOOP (58) in used opcodes", 58 in usedOps)

        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="ReplicatedStorage">
                <Properties><string name="Name">ReplicatedStorage</string></Properties>
                <Item class="ModuleScript">
                  <Properties>
                    <string name="Name">BytecodeMod</string>
                  </Properties>
                </Item>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">BytecodeRunner</string>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">RequireBytecodeMod</string>
                    <ProtectedString name="Source"><![CDATA[
local m = require(game.ReplicatedStorage.BytecodeMod)
print("BC_MOD=" .. tostring(m.mul(14)))
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val (logs, runtime, _) = runXmlPlace(xml, steps = 2) { place ->
            val mod = place.root.getDescendants().first { it.name == "BytecodeMod" }
            mod.scriptBytecode = modBytecode
            val runner = place.root.getDescendants().first { it.name == "BytecodeRunner" }
            runner.scriptBytecode = mainBytecode
            place.copy(scripts = place.scripts + runner)
        }
        runtime.stop()

        val prints = logs.filter { it.first == ConsoleEntry.Level.INFO }.map { it.third }
        val errors = logs.filter { it.first == ConsoleEntry.Level.ERROR }.map { it.third }
        assertTrue("Expected zero errors running bytecode VM, got: $errors", errors.isEmpty())
        assertTrue("Expected bytecode main script output VM_OK:60, got: $prints", prints.any { it == "VM_OK:60" })
        assertTrue("Expected AST Script requiring Bytecode ModuleScript to output BC_MOD=42, got: $prints", prints.any { it == "BC_MOD=42" })
    }

    @Test
    fun `all bundled maps parse scripts with zero missing source and bytecode`() {
        val bundledMaps = listOf(
            "Hm...rbxl",
            "some game.rbxl",
            "classic_crossroads.rbxlx",
            "midnight_skyline.rbxlx",
            "neon_ascent_obby.rbxlx"
        )
        for (name in bundledMaps) {
            val file = resolvePlaceFile(name)
            val place = FileInputStream(file).use { input ->
                RbxPlaceLoader.load(name, name, input)
            }
            assertTrue("Expected scripts in bundled map $name", place.scripts.isNotEmpty())
            val stripped = place.scripts.filter {
                it.scriptSource.isBlank() && it.scriptBytecode == null
            }
            assertTrue(
                "Bundled map $name had ${stripped.size} stripped scripts without source or bytecode: ${stripped.take(5).map { it.name }}",
                stripped.isEmpty()
            )
        }
    }
}
