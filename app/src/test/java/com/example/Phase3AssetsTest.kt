package com.example

import android.content.ContextWrapper
import com.example.rbx.engine.AssetPriorityTier
import com.example.rbx.engine.Etc2Compressor
import com.example.rbx.engine.GpuTextureLruCache
import com.example.rbx.engine.RbxAssetManager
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
import kotlin.math.abs

class Phase3AssetsTest {

    private fun testAssetContext(): Pair<File, ContextWrapper> {
        val dir = kotlin.io.path.createTempDirectory("bloxforge_phase3_test").toFile().apply {
            deleteOnExit()
        }
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
        }
        return dir to ctx
    }

    private fun resolvePlaceFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/places/$name"),
            File("app/src/main/assets/places/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Could not find bundled place '$name'")
    }

    @Test
    fun `prioritized asset queue ranks near spawn sky UI distant world and audio`() {
        val xml = """
            <roblox version="4">
              <Item class="Lighting">
                <Properties><string name="Name">Lighting</string></Properties>
                <Item class="Sky">
                  <Properties>
                    <string name="Name">Sky</string>
                    <string name="SkyboxBk">rbxassetid://2001</string>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterGui">
                <Properties><string name="Name">StarterGui</string></Properties>
                <Item class="ScreenGui">
                  <Properties><string name="Name">HUD</string></Properties>
                  <Item class="ImageLabel">
                    <Properties>
                      <string name="Name">Badge</string>
                      <string name="Image">rbxassetid://2002</string>
                    </Properties>
                  </Item>
                </Item>
              </Item>
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="SpawnLocation">
                  <Properties>
                    <string name="Name">Spawn</string>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="MeshPart">
                  <Properties>
                    <string name="Name">FarStatue</string>
                    <CoordinateFrame name="CFrame"><X>400</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                    <string name="MeshId">rbxassetid://3002</string>
                  </Properties>
                </Item>
                <Item class="MeshPart">
                  <Properties>
                    <string name="Name">MidCrate</string>
                    <CoordinateFrame name="CFrame"><X>250</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                    <string name="MeshId">rbxassetid://3001</string>
                  </Properties>
                </Item>
                <Item class="MeshPart">
                  <Properties>
                    <string name="Name">NearPillar</string>
                    <CoordinateFrame name="CFrame"><X>15</X><Y>0</Y><Z>0</Z></CoordinateFrame>
                    <string name="MeshId">rbxassetid://1001</string>
                  </Properties>
                </Item>
                <Item class="Sound">
                  <Properties>
                    <string name="Name">BGM</string>
                    <string name="SoundId">rbxassetid://4001</string>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("prio_test", "Priority Test", ByteArrayInputStream(xml.toByteArray()))
        val (_, ctx) = testAssetContext()
        val mgr = RbxAssetManager(ctx)

        val queue = mgr.buildPrioritizedAssetQueue(place, Vec3.ZERO)
        assertEquals(listOf("1001", "2001", "2002", "3001", "3002", "4001"), queue.map { it.assetId })
        assertEquals(AssetPriorityTier.NEAR_FOCUS, queue[0].tier)
        assertEquals(AssetPriorityTier.SKY_AND_UI, queue[1].tier)
        assertEquals(AssetPriorityTier.SKY_AND_UI, queue[2].tier)
        assertEquals(AssetPriorityTier.WORLD_PARTS, queue[3].tier)
        assertEquals(AssetPriorityTier.WORLD_PARTS, queue[4].tier)
        assertEquals(AssetPriorityTier.AUDIO_AND_OTHER, queue[5].tier)

        mgr.release()
    }

    @Test
    fun `gpu texture lru evicts oldest unused textures and protects current frame textures`() {
        val deleted = mutableListOf<Int>()
        val cache = GpuTextureLruCache(
            maxBytes = 8L * 1024L * 1024L,
            maxEntries = 3,
            onDeleteTexture = { deleted.add(it) }
        )

        cache.put("texA", texId = 101, byteSize = 2L * 1024L * 1024L, qualityGeneration = 1, currentFrame = 1)
        cache.put("texB", texId = 102, byteSize = 2L * 1024L * 1024L, qualityGeneration = 1, currentFrame = 1)
        cache.put("texC", texId = 103, byteSize = 2L * 1024L * 1024L, qualityGeneration = 1, currentFrame = 2)

        // Touch texA in frame 2 so texB becomes LRU
        assertNotNull(cache.getEntry("texA", currentFrame = 2))

        // Insert texD in frame 3 -> exceeds maxEntries=3, should evict texB (102)
        cache.put("texD", texId = 104, byteSize = 2L * 1024L * 1024L, qualityGeneration = 1, currentFrame = 3)
        assertEquals(listOf(102), deleted)
        assertNull(cache.getEntry("texB", currentFrame = 3))
        assertEquals(3, cache.size)

        // Adding another texture in the SAME frame (frame 4) while touching existing ones:
        // textures used in frame 4 must NOT be evicted mid-frame
        assertNotNull(cache.getEntry("texA", currentFrame = 4))
        assertNotNull(cache.getEntry("texC", currentFrame = 4))
        assertNotNull(cache.getEntry("texD", currentFrame = 4))
        cache.put("texE", texId = 105, byteSize = 2L * 1024L * 1024L, qualityGeneration = 1, currentFrame = 4)
        assertEquals("No current-frame textures should be evicted mid-frame", 1, deleted.size)

        // On frame 5, inserting texF evicts older entries from frame 4
        cache.put("texF", texId = 106, byteSize = 2L * 1024L * 1024L, qualityGeneration = 1, currentFrame = 5)
        assertTrue(deleted.size >= 2)
    }

    @Test
    fun `etc2 compressor builds full mip chain and accurately encodes RGB8 and RGBA8_EAC blocks`() {
        val w = 128
        val h = 128
        val opaquePixels = IntArray(w * h)
        val alphaPixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val r = (x * 2).coerceIn(0, 255)
                val g = (y * 2).coerceIn(0, 255)
                val b = ((x + y) and 0xFF)
                val a = if ((x / 4 + y / 4) % 2 == 0) 255 else 96
                opaquePixels[y * w + x] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                alphaPixels[y * w + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val prepOpaque = Etc2Compressor.prepareFromArgb("1", opaquePixels, w, h, 1024, true)
        assertEquals(Etc2Compressor.GL_COMPRESSED_RGB8_ETC2, prepOpaque.compressedFormat)
        assertFalse(prepOpaque.hasAlpha)
        assertEquals(8, prepOpaque.mipLevels.size)
        assertEquals(32 * 32 * 8, prepOpaque.mipLevels[0].byteSize)
        assertEquals(1, prepOpaque.mipLevels.last().width)
        assertEquals(8, prepOpaque.mipLevels.last().byteSize)

        val prepAlpha = Etc2Compressor.prepareFromArgb("2", alphaPixels, w, h, 1024, true)
        assertEquals(Etc2Compressor.GL_COMPRESSED_RGBA8_ETC2_EAC, prepAlpha.compressedFormat)
        assertTrue(prepAlpha.hasAlpha)
        assertEquals(8, prepAlpha.mipLevels.size)
        assertEquals(32 * 32 * 16, prepAlpha.mipLevels[0].byteSize)

        val topBuf = prepAlpha.mipLevels[0].data.duplicate()
        topBuf.position(0)
        val rawBytes = ByteArray(prepAlpha.mipLevels[0].byteSize)
        topBuf.get(rawBytes)

        val bx = 4; val by = 4
        val blockIdx = by * (w / 4) + bx
        val decoded = Etc2Compressor.decodeBlockToArgb(rawBytes, blockIdx * 16, hasAlpha = true)
        for (x in 0 until 4) {
            for (y in 0 until 4) {
                val orig = alphaPixels[(by * 4 + y) * w + (bx * 4 + x)]
                val dec = decoded[x * 4 + y]
                val da = abs(((orig ushr 24) and 0xFF) - ((dec ushr 24) and 0xFF))
                val dr = abs(((orig ushr 16) and 0xFF) - ((dec ushr 16) and 0xFF))
                val dg = abs(((orig ushr 8) and 0xFF) - ((dec ushr 8) and 0xFF))
                val db = abs((orig and 0xFF) - (dec and 0xFF))
                assertTrue("Alpha error too large ($da) at ($x,$y)", da <= 4)
                assertTrue("RGB error too large ($dr,$dg,$db) at ($x,$y)", dr <= 20 && dg <= 20 && db <= 20)
            }
        }
    }

    @Test
    fun `real bundled rbxl maps build non empty prioritized queues cleanly`() {
        val (_, ctx) = testAssetContext()
        val mgr = RbxAssetManager(ctx)
        for (fileName in listOf("Hm...rbxl", "some game.rbxl")) {
            val place = FileInputStream(resolvePlaceFile(fileName)).use {
                RbxPlaceLoader.load(fileName, fileName, it)
            }
            val focus = place.spawnLocations.firstOrNull()?.cframe?.position ?: Vec3.ZERO
            val queue = mgr.buildPrioritizedAssetQueue(place, focus)
            assertTrue("Expected prioritized assets in $fileName", queue.isNotEmpty())
            for (i in 0 until queue.size - 1) {
                assertTrue("Queue must be sorted by priority", queue[i] <= queue[i + 1])
            }
        }
        mgr.release()
    }
}
