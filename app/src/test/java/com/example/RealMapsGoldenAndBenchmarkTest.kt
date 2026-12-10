package com.example

import android.content.ContextWrapper
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import kotlin.system.measureNanoTime

class RealMapsGoldenAndBenchmarkTest {

    private fun testAssetContext(): ContextWrapper {
        val dir = kotlin.io.path.createTempDirectory("bloxforge_golden_test").toFile().apply {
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
    fun `golden test Hm rbxl loads exact instance part script and zero warning counts`() {
        val file = resolvePlaceFile("Hm...rbxl")
        val place = FileInputStream(file).use { input ->
            RbxPlaceLoader.load("hm_golden", "Hm...", input)
        }
        assertEquals("RBXL", place.format)
        assertTrue("Unexpected parser warnings in Hm...rbxl: ${place.warnings}", place.warnings.isEmpty())
        assertEquals(187_245, place.instancesById.size)
        assertEquals(54_592, place.allParts.size)
        assertEquals(1_065, place.scripts.size)
        assertEquals(3_944, place.constraints.size)
        assertEquals(1, place.spawnLocations.size)
    }

    @Test
    fun `golden test some game rbxl loads exact instance part script and zero warning counts`() {
        val file = resolvePlaceFile("some game.rbxl")
        val place = FileInputStream(file).use { input ->
            RbxPlaceLoader.load("some_game_golden", "some game", input)
        }
        assertEquals("RBXL", place.format)
        assertTrue("Unexpected parser warnings in some game.rbxl: ${place.warnings}", place.warnings.isEmpty())
        assertEquals(6_974, place.instancesById.size)
        assertEquals(2_182, place.allParts.size)
        assertEquals(4, place.scripts.size)
        assertEquals(564, place.constraints.size)
        assertEquals(1, place.spawnLocations.size)
    }

    @Test
    fun `frame time benchmark steps and captures render snapshots within budget`() {
        for (fileName in listOf("classic_crossroads.rbxlx", "some game.rbxl")) {
            val file = resolvePlaceFile(fileName)
            val place = FileInputStream(file).use { input ->
                RbxPlaceLoader.load(fileName, fileName, input)
            }
            val assetManager = RbxAssetManager(testAssetContext())
            val controller = EngineController(place, assetManager)
            try {
                // Warmup 5 frames (script startup + initial spatial index build)
                repeat(5) {
                    controller.stepFrame(1f / 60f)
                    controller.captureRenderSnapshot()
                }

                val frameTimesMs = DoubleArray(60)
                for (i in frameTimesMs.indices) {
                    val ns = measureNanoTime {
                        controller.stepFrame(1f / 60f)
                        val snap = controller.captureRenderSnapshot()
                        assertTrue("Expected non-zero total parts in snapshot for $fileName", snap.totalPartCount > 0)
                    }
                    frameTimesMs[i] = ns / 1_000_000.0
                }

                val sorted = frameTimesMs.sortedArray()
                val avgMs = frameTimesMs.average()
                val p95Ms = sorted[(sorted.size * 0.95).toInt().coerceAtMost(sorted.lastIndex)]

                assertTrue(
                    "Frame time benchmark exceeded budget on $fileName: avg=${"%.2f".format(avgMs)}ms, p95=${"%.2f".format(p95Ms)}ms",
                    avgMs < 50.0 && p95Ms < 120.0
                )
            } finally {
                controller.release()
                assetManager.release()
            }
        }
    }
}
