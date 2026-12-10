package com.example

import android.content.ContextWrapper
import com.example.rbx.engine.ConsoleEntry
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.FrameTimingAccumulator
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.engine.RenderTelemetry
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets

class Phase0InstrumentationTest {

    private fun testAssetContext(): ContextWrapper {
        val dir = kotlin.io.path.createTempDirectory("bloxforge_phase0_test").toFile().apply {
            deleteOnExit()
        }
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
        }
    }

    private fun resolvePlaceFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/places/$name"),
            File("app/src/main/assets/places/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Could not find bundled place '$name' in ${candidates.map { it.absolutePath }}")
    }

    @Test
    fun `unimplemented api logger warns once per member and ranks hits`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">ProbeScript</string>
                    <ProtectedString name="Source"><![CDATA[
local a = workspace.MissingFeatureA
local b = workspace.MissingFeatureA
local c = workspace.MissingFeatureA
local d = workspace.MissingFeatureB
local s1 = game:GetService("FakeTelemetryService")
local s2 = game:GetService("FakeTelemetryService")
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("api_test", "API Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val logs = mutableListOf<Triple<ConsoleEntry.Level, String, String>>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            logs.add(Triple(lvl, src, msg))
        })

        runtime.startAllScripts()
        runtime.step(0.016f)
        runtime.stop()

        val report = runtime.getUnimplementedApiReport()
        assertEquals(3, report.size)
        assertEquals("Workspace.MissingFeatureA", report[0].apiKey)
        assertEquals(3, report[0].count)
        assertEquals("ProbeScript", report[0].sampleScript)
        assertEquals(2, report[0].sampleLine)

        assertEquals("DataModel.GetService(FakeTelemetryService)", report[1].apiKey)
        assertEquals(2, report[1].count)

        assertEquals("Workspace.MissingFeatureB", report[2].apiKey)
        assertEquals(1, report[2].count)

        val warnCountForA = logs.count {
            it.first == ConsoleEntry.Level.WARN && it.third.contains("Workspace.MissingFeatureA")
        }
        assertEquals("Should emit exactly one WARN per unique Class.Member", 1, warnCountForA)
    }

    @Test
    fun `real bundled rbxl maps execute cleanly and produce ranked missing api report`() {
        for (fileName in listOf("Hm...rbxl", "some game.rbxl")) {
            val file = resolvePlaceFile(fileName)
            val place = FileInputStream(file).use { input ->
                RbxPlaceLoader.load(fileName, fileName, input)
            }
            assertTrue("Expected parts in $fileName", place.allParts.isNotEmpty())
            val physics = PhysicsWorld(place)
            val errors = mutableListOf<String>()
            val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
                if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
            })
            runtime.startAllScripts()
            repeat(5) {
                runtime.step(0.016f)
                physics.step(0.016f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
            }
            runtime.stop()

            assertTrue("Unexpected runtime errors in $fileName: $errors", errors.isEmpty())
            val report = runtime.getUnimplementedApiReport()
            val summary = runtime.formatUnimplementedApiSummary()
            assertTrue(summary.startsWith("Unimplemented APIs"))
            for (i in 0 until report.size - 1) {
                assertTrue(report[i].count >= report[i + 1].count)
            }
        }
    }

    @Test
    fun `script runtime error reports script name line number and nested stack trace`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
              </Item>
              <Item class="ServerScriptService">
                <Properties><string name="Name">ServerScriptService</string></Properties>
                <Item class="Script">
                  <Properties>
                    <string name="Name">CrashScript</string>
                    <ProtectedString name="Source"><![CDATA[
local function innerBoom()
    local x = 10
    error("something broke")
end

local function outerCall()
    innerBoom()
end

outerCall()
]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("err_test", "Err Test", ByteArrayInputStream(xml.toByteArray()))
        val physics = PhysicsWorld(place)
        val errors = mutableListOf<String>()
        val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
            if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src => $msg")
        })

        runtime.startAllScripts()
        runtime.step(0.016f)
        runtime.stop()

        assertEquals("Expected 1 script error, got: $errors", 1, errors.size)
        val errText = errors.first()
        assertTrue("Expected script:line header in '$errText'", errText.contains("CrashScript:4: something broke"))
        assertTrue("Expected Stack Begin in '$errText'", errText.contains("Stack Begin"))
        assertTrue("Expected innerBoom frame in '$errText'", errText.contains("CrashScript:4 in innerBoom"))
        assertTrue("Expected outerCall frame in '$errText'", errText.contains("CrashScript:8 in outerCall"))
        assertTrue("Expected <main> frame in '$errText'", errText.contains("CrashScript:11 in <main>"))
        assertTrue("Expected Stack End in '$errText'", errText.contains("Stack End"))
    }

    @Test
    fun `asset manager records failure reasons and formats summary report`() {
        val manager = RbxAssetManager(testAssetContext())
        manager.clearCache()

        val validV1Mesh = """
            version 1.01
            1
            [0,0,0][0,1,0][0,0,0][1,0,0][0,1,0][1,0,0][0,0,1][0,1,0][0,1,0]
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        assertTrue(manager.recordDecodeOrFailure("1001", validV1Mesh))
        assertFalse(manager.recordDecodeOrFailure("1002", "not a mesh or image".toByteArray()))
        manager.recordExternalFailure("1003", "HTTP 403 (no auth)")
        manager.recordExternalFailure("1004", "HTTP 403 (no auth)")

        val summary = manager.buildMissSummaryForIds(listOf("1001", "1002", "1003", "1004"))
        assertEquals(4, summary.requested)
        assertEquals(1, summary.succeeded)
        assertEquals(3, summary.failed)
        assertEquals(2, summary.byReason["HTTP 403 (no auth)"])
        assertEquals(1, summary.byReason["Decode failed"])
        assertEquals("4 requested, 1 ok, 2 HTTP 403 (no auth), 1 Decode failed", summary.formatSummaryLine())

        manager.release()
    }

    @Test
    fun `engine controller tracks simulation phase timings and frame hitches`() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties>
                    <string name="Name">Floor</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>20</X><Y>2</Y><Z>20</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("perf_test", "Perf Test", ByteArrayInputStream(xml.toByteArray()))
        val assetManager = RbxAssetManager(testAssetContext())
        val controller = EngineController(place, assetManager)

        controller.stepFrame(0.016f)
        val snapshot = controller.captureRenderSnapshot()
        assertEquals(1, snapshot.totalPartCount)
        assertTrue(controller.phaseTimings.physicsMs >= 0f)
        assertTrue(controller.phaseTimings.luauMs >= 0f)
        assertTrue(controller.phaseTimings.audioMs >= 0f)
        assertTrue(controller.phaseTimings.snapshotMs >= 0f)

        val tracker: FrameTimingAccumulator = controller.frameTimings
        tracker.recordFrame(frameMs = 12.5f, glMs = 4.2f)
        tracker.recordFrame(frameMs = 42.0f, glMs = 18.0f)
        tracker.recordFrame(frameMs = 15.0f, glMs = 5.0f)
        tracker.recordFrame(frameMs = 36.4f, glMs = 14.0f)

        assertEquals(2, tracker.hitchCount)
        assertEquals(36.4f, tracker.lastHitchMs, 0.001f)

        val pt = controller.phaseTimings
        controller.updateTelemetry(
            RenderTelemetry(
                fps = 60,
                drawCalls = 12,
                partCount = snapshot.totalPartCount,
                visibleParts = snapshot.opaqueParts.size,
                frameMs = tracker.smoothFrameMs,
                physicsMs = pt.physicsMs,
                luauMs = pt.luauMs,
                audioMs = pt.audioMs,
                snapshotMs = pt.snapshotMs,
                glMs = tracker.smoothGlMs,
                hitchCount = tracker.hitchCount,
                lastHitchMs = tracker.lastHitchMs
            )
        )

        val hud = controller.hudState.value
        assertEquals(2, hud.telemetry.hitchCount)
        assertEquals(36.4f, hud.telemetry.lastHitchMs, 0.001f)
        assertTrue(hud.telemetry.frameMs > 0f)

        controller.release()
        assetManager.release()
    }
}
