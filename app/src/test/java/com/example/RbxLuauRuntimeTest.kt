package com.example

import com.example.rbx.engine.LuauBytecodeVm
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.ParticleSystem
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.model.NormalId
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class RbxLuauRuntimeTest {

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
        assertEquals(7, physics.buildAvatarLimbs().size)
        runtime.activateEquippedTool()
        assertTrue(logs.contains("Activated tool!"))

        particles.emitBurst(place.particleEmitters.first(), 10)
        particles.step(0.05f)
        assertEquals(10, particles.snapshotRenders().size)
        runtime.stop()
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

local co = coroutine.create(function(a)
  local b = coroutine.yield(a + 10)
  return b * 2
end)
local ok1, r1 = coroutine.resume(co, 5)
local st1 = coroutine.status(co)
local ok2, r2 = coroutine.resume(co, 7)
local w = coroutine.wrap(function(x) return x + 3 end)
setStat("Co", tostring(ok1) .. ":" .. tostring(r1) .. ":" .. st1 .. ":" .. tostring(r2) .. ":" .. tostring(w(4)))

local bw = bit32.bxor(bit32.band(0xF0, 0x3C), bit32.lshift(1, 2))
local ulen = utf8.len("Hi🚀")
setStat("BitUtf", tostring(bw) .. ":" .. tostring(ulen))

local s1, e1, key, num = string.find("score=42!", "(%a+)=(%d+)")
local subbed, cnt = string.gsub("a1 b22", "(%a)(%d+)", function(ch, n) return ch .. ":" .. tostring(tonumber(n) * 2) end)
local sum = 0
local idx = 1
repeat
  sum = sum + idx
  idx = idx + 1
until idx > 4
setStat("Pat", key .. "/" .. num .. "/" .. subbed .. "/" .. tostring(sum))

local rot = CFrame.fromAxisAngle(Vector3.new(0, 1, 0), math.pi * 0.5)
local ident = rot * rot:Inverse()
setStat("CfInv", tostring(math.floor(ident.Position.Magnitude + 0.5)))

local crate = workspace:FindFirstChild("TaggedCrate")
CollectionService:AddTag(crate, "Collectible")
local tagged = CollectionService:GetTagged("Collectible")
setStat("TagCnt", tostring(#tagged) .. ":" .. tostring(CollectionService:HasTag(crate, "Collectible")))
local tempBox = workspace:FindFirstChild("DisposableBox")
Debris:AddItem(tempBox, 0.25)

local path = PathfindingService:CreatePath({AgentRadius = 2})
path:ComputeAsync(Vector3.new(0, 4, 0), Vector3.new(18, 4, 18))
local wps = path:GetWaypoints()
setStat("Path", path.Status .. ":" .. tostring(#wps >= 2))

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

            assertNotNull(place.workspace.findFirstChild("DisposableBox"))
            runtime.step(0.35f)
            assertEquals(null, place.workspace.findFirstChild("DisposableBox"))
            runtime.stop()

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
                        </ProtectedString></Properties></Item>
                      </Item>
                    </roblox>
                    """.trimIndent().toByteArray()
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

local nVal = math.noise(0.5, 1.2, -0.3)
assert(math.sign(-9) == -1 and math.atan2(1, 0) > 1.5 and math.huge > 1e300)
local unixTs = DateTime.now().UnixTimestamp
local clk = os.clock()
assert(unixTs > 1500000000 and clk >= 0)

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
        repeat(20) { runtime.step(0.016f) }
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

local rig = workspace:FindFirstChild("RigModel")
local cloned = rig:Clone()
local clonedA = cloned:FindFirstChild("PartA")
local clonedB = cloned:FindFirstChild("PartB")
local clonedWeld = cloned:FindFirstChild("ABWeld")
assert(clonedWeld.Part0 == clonedA and clonedWeld.Part1 == clonedB)
assert(clonedA ~= rig:FindFirstChild("PartA"))

local encoded = HttpService:JSONEncode({ hello = "world", n = 7 })
local decoded = HttpService:JSONDecode(encoded)
local guid = HttpService:GenerateGUID(false)
local urlEnc = HttpService:UrlEncode("a b+c")
assert(decoded.hello == "world" and decoded.n == 7 and #guid == 36 and urlEnc == "a%20b%2Bc", "http:" .. urlEnc)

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

local gate = workspace:WaitForChild("GateModel")
local pA = gate:FindFirstChild("PillarA")
gate.PrimaryPart = pA
local boxCf, boxSz = gate:GetBoundingBox()
assert(boxSz.X > 13.9 and boxSz.Y > 3.9, "GetBoundingBox extents mismatch")
gate:PivotTo(CFrame.new(50, 10, 0))
assert((pA.Position - Vector3.new(50, 10, 0)).Magnitude < 0.01, "Model:PivotTo should translate child parts")

local sHit = workspace:Spherecast(Vector3.new(50, 22, 0), 1.5, Vector3.new(0, -30, 0))
assert(sHit ~= nil and sHit.Instance == pA, "Spherecast should hit PillarA")
local ghostHit = workspace:Raycast(Vector3.new(60, 20, 0), Vector3.new(0, -30, 0))
assert(ghostHit == nil, "CanQuery=false PillarB should be ignored by default Raycast")
local radParts = workspace:GetPartBoundsInRadius(Vector3.new(50, 10, 0), 3)
assert(#radParts == 1 and radParts[1] == pA, "GetPartBoundsInRadius should find PillarA only")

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
local m = workspace:FindFirstChild("FalseModule")
assert(require(m) == false and require(m) == false and _G.ModRuns == 1, "Module cache should store false/nil")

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

local r1 = Random.new(12345)
local r2 = r1:Clone()
assert(r1:NextInteger(1, 1000) == r2:NextInteger(1, 1000), "Random Clone deterministic")
local uv = r1:NextUnitVector()
assert(math.abs(uv.Magnitude - 1) < 0.001, "NextUnitVector length 1")
local deck = {1, 2, 3, 4, 5}
r1:Shuffle(deck)
assert(#deck == 5, "Shuffle preserves length")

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

assert(math.map(5, 0, 10, 100, 200) == 150, "math.map")
assert(type(debug.traceback()) == "string", "debug.traceback")
local sparse = {[1] = "a", [7] = "b"}
assert(table.maxn(sparse) == 7, "table.maxn")
local TweenService = game:GetService("TweenService")
assert(TweenService:GetValue(0.5, Enum.EasingStyle.Linear, Enum.EasingDirection.In) == 0.5, "TweenService:GetValue")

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

local function echoFirst<T>(val: T, ...: number): ...string
    return tostring(val)
end
local typedFn: <U>(U) -> ...string = echoFirst
assert(typedFn(42, 1, 2) == "42", "generic type annotation")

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

local terrain = workspace.Terrain
assert(terrain ~= nil, "Workspace.Terrain should exist")
terrain.WaterColor = Color3.fromRGB(20, 120, 210)
terrain:FillBlock(CFrame.new(30, 2, 0), Vector3.new(6, 4, 6), Enum.Material.Grass)
terrain:FillBall(Vector3.new(40, 4, 0), 3, Enum.Material.Rock)
assert(#terrain:GetChildren() >= 2, "Terrain FillBlock/FillBall should populate terrain cells")

local svcs = {
    "GuiService", "TextService", "TextChatService", "Chat", "Teams",
    "TeleportService", "BadgeService", "PolicyService", "LocalizationService",
    "ProximityPromptService", "PhysicsService", "HapticService", "GroupService"
}
for _, sName in ipairs(svcs) do
    assert(game:GetService(sName) ~= nil, "Missing service: " .. sName)
end
assert(UIS:GetPlatform() == "Android", "Platform should be Android")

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
        val modBc = buildBytecodeV4(
            strings = emptyList(),
            insns = intArrayOf(
                encodeAbc(4, 0, 42, 0),
                encodeAbc(22, 0, 2, 0)
            ),
            constants = emptyList()
        )
        val mainBc = buildBytecodeV4(
            strings = listOf("_G", "VmSum"),
            insns = intArrayOf(
                encodeAbc(7, 0, 0, 0), 0,
                encodeAbc(5, 1, 1, 0),
                encodeAbc(39, 2, 1, 2),
                encodeAbc(16, 2, 0, 0), 3,
                encodeAbc(22, 0, 1, 0)
            ),
            constants = listOf(
                Pair(3, 1),
                Pair(2, 100.0),
                Pair(2, 7.0),
                Pair(3, 2)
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

_G.SpinTicks = 0
task.spawn(function()
    while true do
        _G.SpinTicks += 1
    end
end)

local bal = string.match("fn(a(b)c) end", "%b()")
local frontier = string.match("123abc456", "%f[%a]%a+")

PhysicsService:RegisterCollisionGroup("Sensors")
PhysicsService:RegisterCollisionGroup("Ghosts")
PhysicsService:CollisionGroupSetCollidable("Sensors", "Ghosts", false)
local rp = RaycastParams.new()
rp.CollisionGroup = "Sensors"
local rHit = workspace:Raycast(Vector3.new(0, 3, 0), Vector3.new(0, 0, -40), rp)
local rayName = if rHit then rHit.Instance.Name else "NONE"

workspace:FindFirstChild("WorkerActor"):SendMessage("Compute", 14)

local ods = DataStoreService:GetOrderedDataStore("Ranks")
ods:SetAsync("Alice", 50)
ods:SetAsync("Bob", 120)
ods:SetAsync("Cara", 90)
local pages = ods:GetSortedAsync(false, 2)
local topPage = pages:GetCurrentPage()

local bot = Players:CreateVirtualPlayer("Bot2")
local clientPings = 0
local ev = Instance.new("RemoteEvent", Rep)
ev.Name = "Broadcast"
ev.OnClientEvent:Connect(function(msg)
    clientPings += 1
end)
ev:FireAllClients("hi")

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
        out.write(4)
        out.write(1)
        writeVarInt(strings.size)
        for (s in strings) {
            val sb = s.toByteArray(StandardCharsets.UTF_8)
            writeVarInt(sb.size)
            out.write(sb)
        }
        writeVarInt(1)
        out.write(16)
        out.write(0)
        out.write(0)
        out.write(0)
        out.write(0)
        writeVarInt(0)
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
        writeVarInt(0)
        out.write(0)
        out.write(0)
        writeVarInt(0)
        return out.toByteArray()
    }
}
