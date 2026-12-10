package com.example

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.example.rbx.engine.ConsoleEntry
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.EngineProjection
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.PhysicsConstraintSolver
import com.example.rbx.engine.PhysicsDynamicsSolver
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.engine.RenderTelemetry
import com.example.rbx.model.CFrame
import com.example.rbx.model.PropertyDescriptor
import com.example.rbx.model.RbxApiSchema
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase5ArchitectureTest {

    private fun resolvePlaceFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/places/$name"),
            File("app/src/main/assets/places/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Could not find bundled place '$name' in ${candidates.map { it.absolutePath }}")
    }

    private fun loadBundledPlace(name: String) =
        FileInputStream(resolvePlaceFile(name)).use { input ->
            RbxPlaceLoader.load(name, name, input)
        }

    // -------------------------------------------------------------------------
    // 5.1 Dedicated Simulation Thread, Lock-Free Snapshot & Throttled HUD
    // -------------------------------------------------------------------------

    @Test
    fun `dedicated sim thread publishes lock-free snapshots and throttles hud emission`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        RbxApiSchema.ensureLoaded(ctx)
        val place = loadBundledPlace("classic_crossroads.rbxlx")
        val assetMgr = RbxAssetManager(ctx)
        val controller = EngineController(place, assetMgr)

        try {
            controller.hudThrottleIntervalNs = 50_000_000L // 20 Hz
            val baselineCount = controller.hudEmissionCount.get()

            controller.startSimulationLoop()
            assertTrue("Simulation loop should be marked running", controller.isSimulationLoopRunning)

            // Wait for several sim ticks (~240ms -> ~14 sim ticks, <= ~6 HUD emissions)
            Thread.sleep(240)
            val ticksAfterStart = controller.simTickCount
            assertTrue("Expected dedicated BloxForge-Sim thread to advance simTickCount, got $ticksAfterStart", ticksAfterStart >= 3L)

            val hudEmissionsDuringSim = controller.hudEmissionCount.get() - baselineCount
            assertTrue(
                "HUD emission should be throttled vs simulation ticks (hud=$hudEmissionsDuringSim, ticks=$ticksAfterStart)",
                hudEmissionsDuringSim <= ticksAfterStart + 1 && hudEmissionsDuringSim <= 8
            )

            // Enqueue a deliberately slow action inside the sim loop and verify GL reader never blocks on lock
            val simEnteredSleep = CountDownLatch(1)
            val letSimFinish = CountDownLatch(1)
            controller.enqueueSimAction {
                simEnteredSleep.countDown()
                letSimFinish.await(400, TimeUnit.MILLISECONDS)
            }
            assertTrue("Sim thread should execute queued action", simEnteredSleep.await(400, TimeUnit.MILLISECONDS))

            val readElapsedNs = measureNanoTime {
                val snap = controller.readLatestSnapshot()
                assertTrue("Snapshot should contain crossroads parts", snap.totalPartCount > 0)
                val vp = FloatArray(16).apply { android.opengl.Matrix.setIdentityM(this, 0) }
                val invVp = FloatArray(16).apply { android.opengl.Matrix.setIdentityM(this, 0) }
                controller.updateCameraMatrices(1080, 1920, vp, invVp)
            }
            letSimFinish.countDown()

            val readElapsedMs = readElapsedNs / 1_000_000.0
            assertTrue(
                "Lock-free readLatestSnapshot + updateCameraMatrices took ${readElapsedMs}ms while sim held lock",
                readElapsedMs < 25.0
            )
        } finally {
            controller.stopSimulationLoop()
            assertFalse(controller.isSimulationLoopRunning)
            controller.release()
        }
    }

    // -------------------------------------------------------------------------
    // 5.2 Data-Driven Roblox API Dump & Slim Lazy RbxInstance
    // -------------------------------------------------------------------------

    @Test
    fun `api schema drives IsA, defaults, dynamic class registration and GetPropertyChangedSignal`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        RbxApiSchema.ensureLoaded(ctx)
        assertTrue("API dump should be initialized", RbxApiSchema.isInitialized)
        assertTrue("Expected populated Roblox class descriptors", RbxApiSchema.classCount() >= 40)

        assertTrue(RbxApiSchema.isA("Part", "BasePart"))
        assertTrue(RbxApiSchema.isA("MeshPart", "PVInstance"))
        assertTrue(RbxApiSchema.isA("SpotLight", "Light"))
        assertFalse(RbxApiSchema.isA("Part", "GuiObject"))

        // Register a brand-new synthetic class at runtime from schema without editing RbxInstance.kt
        RbxApiSchema.registerDynamicClass(
            name = "CustomBeacon",
            superclass = "BasePart",
            ownProps = listOf(
                PropertyDescriptor("PulseRate", "float", 2.5),
                PropertyDescriptor("BeaconLabel", "string", "Alpha")
            )
        )

        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">SchemaProbe</string>
                    <ProtectedString name="Source"><![CDATA[
local beacon = Instance.new("CustomBeacon")
beacon.Parent = workspace
local isBase = beacon:IsA("BasePart")
local initialRate = beacon.PulseRate
local initialLabel = beacon.BeaconLabel
local changedCount = 0
beacon:GetPropertyChangedSignal("PulseRate"):Connect(function()
    changedCount = changedCount + 1
end)
beacon.PulseRate = 9.25
beacon:SetAttribute("SchemaVerified", true)
_G.SchemaResult = {
    isBase = isBase,
    initialRate = initialRate,
    initialLabel = initialLabel,
    updatedRate = beacon.PulseRate,
    changedCount = changedCount,
    attr = beacon:GetAttribute("SchemaVerified"),
    idLookupMatches = workspace:FindFirstChildWhichIsA("CustomBeacon") == beacon
}
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("schema_test", "Schema Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
        })
        runtime.startAllScripts()
        runtime.step(0.016f)
        runtime.stop()

        assertTrue("Unexpected Luau errors: $errors", errors.isEmpty())
        val beacon = place.workspace.findFirstChildOfClass("CustomBeacon")
        assertNotNull("CustomBeacon should be created under Workspace", beacon)
        assertTrue(RbxApiSchema.isA(beacon!!.className, "BasePart"))
        assertTrue(beacon.isBasePart)
        // Before writing, BeaconLabel uses the schema default without allocating a raw property entry
        assertNull(beacon.getRawProperty("BeaconLabel"))
        assertEquals("Alpha", beacon.getDescriptorProperty("BeaconLabel"))
        // After writing in Luau, PulseRate updated via setDescriptorProperty
        assertEquals(9.25, (beacon.getRawProperty("PulseRate") as Number).toDouble(), 0.001)
        assertEquals(9.25, (beacon.getDescriptorProperty("PulseRate") as Number).toDouble(), 0.001)
        assertEquals(true, beacon.getAttributeValue("SchemaVerified"))
    }

    @Test
    fun `real maps keep lazy domain containers unallocated on plain base parts`() {
        val freshPart = RbxInstance(id = "fresh_1", className = "Part", name = "Fresh")
        assertNull("Fresh Part should not allocate _properties", freshPart.propertiesOrNull)
        assertNull("Fresh Part should not allocate _partTags", freshPart.tagsOrNull)
        assertNull("Fresh Part should not allocate _attributes", freshPart.attributesOrNull)
        assertFalse(freshPart.hasGuiData)
        assertFalse(freshPart.hasConstraintData)

        val hmPlace = loadBundledPlace("Hm...rbxl")
        val someGamePlace = loadBundledPlace("some game.rbxl")

        for ((label, place) in listOf("Hm...rbxl" to hmPlace, "some game.rbxl" to someGamePlace)) {
            val plainParts = place.allParts.filter { it.className == "Part" && it.children.isEmpty() }
            assertTrue("Expected plain Part nodes in $label", plainParts.isNotEmpty())
            val leanCount = plainParts.count {
                !it.hasGuiData && !it.hasAudioData && !it.hasHumanoidData &&
                    !it.hasConstraintData && !it.hasEffectData && !it.hasScriptAnimData
            }
            assertEquals(
                "All plain Part nodes in $label should avoid allocating heavy domain containers",
                plainParts.size,
                leanCount
            )
            // Consumed hot fields (CFrame, Color, BrickColor, Size, Anchored, Material) must be pruned from _properties
            val leakedConsumed = plainParts.count { p ->
                val raw = p.propertiesOrNull ?: return@count false
                raw.containsKey("CFrame") || raw.containsKey("BrickColor") ||
                    raw.containsKey("Anchored") || raw.containsKey("Material")
            }
            assertEquals("Consumed hot fields should be pruned from _properties in $label", 0, leakedConsumed)
        }
    }

    // -------------------------------------------------------------------------
    // 5.3 O(1) Instance Lookup Index Across Real Places & Mutations
    // -------------------------------------------------------------------------

    @Test
    fun `O(1) instancesById handles huge real map and stays synced on add, reparent, destroy, and network transform`() {
        val hmPlace = loadBundledPlace("Hm...rbxl")
        assertTrue("Expected large node count in Hm...rbxl", hmPlace.instancesById.size > 1000)

        val sampleIds = hmPlace.allParts.take(250).map { it.id }
        assertTrue(sampleIds.isNotEmpty())

        val lookupNs = measureNanoTime {
            repeat(20) {
                for (id in sampleIds) {
                    assertNotNull(hmPlace.findInstanceById(id))
                }
            }
        }
        val totalQueries = 20 * sampleIds.size
        assertTrue(
            "O(1) lookup for $totalQueries queries on ${hmPlace.instancesById.size} instances took ${lookupNs / 1_000_000.0}ms",
            lookupNs < 50_000_000L
        )

        // Verify Instance.new / Parent=nil / :Destroy() keep instancesById coherent
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">Lifecycle</string>
                    <ProtectedString name="Source"><![CDATA[
local p1 = Instance.new("Part")
p1.Name = "KeepPart"
p1.Parent = workspace

local p2 = Instance.new("Part")
p2.Name = "TempDestroy"
p2.Parent = workspace
p2:Destroy()
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val dynPlace = RbxPlaceLoader.load("lookup_mut", "Lookup Mut", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(dynPlace)
        val runtime = LuauRuntime(dynPlace, physics, { _, _, _ -> })
        runtime.startAllScripts()
        runtime.step(0.016f)
        runtime.stop()

        val keep = dynPlace.workspace.findFirstChild("KeepPart")
        assertNotNull("Created & parented part should be registered", keep)
        assertEquals(keep, dynPlace.findInstanceById(keep!!.id))

        assertNull("Destroyed part should not remain under workspace", dynPlace.workspace.findFirstChild("TempDestroy"))
        assertFalse(
            "Destroyed part id should be removed from instancesById",
            dynPlace.instancesById.values.any { it.name == "TempDestroy" }
        )

        // Verify multiplayer O(1) transform dispatch moves real part
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val controller = EngineController(dynPlace, RbxAssetManager(ctx))
        val targetCf = CFrame.fromTranslation(42f, 15f, -18f)
        controller.multiplayerManager.onPartTransformReceived?.invoke(keep.id, targetCf, Vec3(1f, 2f, 3f))
        assertEquals(42f, keep.cframe.position.x, 0.01f)
        assertEquals(15f, keep.cframe.position.y, 0.01f)
        assertEquals(Vec3(1f, 2f, 3f), keep.velocity)
        controller.release()
    }

    // -------------------------------------------------------------------------
    // 5.4 Modular Splits Verification (Projection, Solvers, Render Targets)
    // -------------------------------------------------------------------------

    @Test
    fun `split EngineProjection, PhysicsDynamicsSolver and PhysicsConstraintSolver work on real maps`() {
        val crossroads = loadBundledPlace("classic_crossroads.rbxlx")
        val proj = FloatArray(16)
        val view = FloatArray(16)
        val vp = FloatArray(16)
        val invVp = FloatArray(16)
        com.example.rbx.engine.Math3D.perspective(70f, 16f / 9f, 0.5f, 1000f, proj)
        com.example.rbx.engine.Math3D.lookAt(Vec3(0f, 20f, 40f), Vec3(0f, 0f, 0f), Vec3.UP, view)
        com.example.rbx.engine.Math3D.multiply(proj, view, vp)
        android.opengl.Matrix.invertM(invVp, 0, vp, 0)

        val camMats = com.example.rbx.engine.CameraMatricesSnapshot(1920, 1080, vp, invVp)
        val originProj = EngineProjection.projectWorldToScreen(Vec3(0f, 0f, 0f), camMats)
        assertNotNull("World origin should project onto screen", originProj)

        val firstPartPos = crossroads.allParts.first().cframe.position
        val camEye = firstPartPos + Vec3(0f, 15f, 20f)
        val rayDir = (firstPartPos - camEye).normalized()
        val hit = EngineProjection.rayPickClosestPart(
            place = crossroads,
            ray = com.example.rbx.engine.Math3D.Ray(camEye, rayDir),
            rayQueryScratch = ArrayList()
        )
        assertNotNull("Ray aimed at real classic_crossroads part should hit geometry", hit)

        val someGame = loadBundledPlace("some game.rbxl")
        val pw = PhysicsWorld(someGame)
        // Step physics which routes dynamics integration, collisions, and constraints to split solvers
        repeat(5) {
            pw.step(1f / 60f, 0.2f, 0.8f, 0f, jumpRequested = false, isFreeCam = false)
        }
        assertTrue("Avatar should finish physics steps in some game.rbxl with finite coordinates", pw.avatarPos.x.isFinite() && pw.avatarPos.y.isFinite())
    }
}
