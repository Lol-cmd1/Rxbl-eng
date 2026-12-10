package com.example

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.rbx.engine.BitmapLruCache
import com.example.rbx.engine.Etc2Compressor
import com.example.rbx.engine.FailureKind
import com.example.rbx.engine.GraphicsQuality
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.parser.RbxPlaceLoader
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase3AssetsRobolectricTest {

    private fun makePngBytes(width: Int, height: Int, withAlpha: Boolean = false): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(if (withAlpha) Color.argb(180, 40, 160, 220) else Color.rgb(40, 160, 220))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun validV1MeshBytes(): ByteArray = """
        version 1.01
        1
        [0,0,0][0,1,0][0,0,0][1,0,0][0,1,0][1,0,0][0,0,1][0,1,0][0,1,0]
    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

    @Test
    fun `parallel loader fetches multiple assets concurrently and supports batch endpoint`() = runBlocking {
        val activeCalls = AtomicInteger(0)
        val maxObservedConcurrency = AtomicInteger(0)
        val batchCalls = AtomicInteger(0)
        val meshPayload = validV1MeshBytes()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/v1/assets/batch") { exchange ->
            batchCalls.incrementAndGet()
            val body = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val arr = JSONArray(body)
            val respArr = JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val reqId = obj.getString("requestId")
                val assetId = obj.getLong("assetId")
                respArr.put(
                    JSONObject().apply {
                        put("requestId", reqId)
                        put("location", "$baseUrl/cdn/$assetId")
                    }
                )
            }
            val out = respArr.toString().toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(200, out.size.toLong())
            exchange.responseBody.use { it.write(out) }
        }
        server.createContext("/cdn/") { exchange ->
            val cur = activeCalls.incrementAndGet()
            maxObservedConcurrency.updateAndGet { prev -> maxOf(prev, cur) }
            try {
                Thread.sleep(60)
                exchange.sendResponseHeaders(200, meshPayload.size.toLong())
                exchange.responseBody.use { it.write(meshPayload) }
            } finally {
                activeCalls.decrementAndGet()
            }
        }
        server.start()

        try {
            val partsXml = (5001..5012).joinToString("\n") { id ->
                """
                <Item class="MeshPart">
                  <Properties>
                    <string name="Name">Part$id</string>
                    <string name="MeshId">rbxassetid://$id</string>
                  </Properties>
                </Item>
                """.trimIndent()
            }
            val xml = """
                <roblox version="4">
                  <Item class="Workspace">
                    <Properties><string name="Name">Workspace</string></Properties>
                    $partsXml
                  </Item>
                </roblox>
            """.trimIndent()
            val place = RbxPlaceLoader.load("par_test", "Parallel", ByteArrayInputStream(xml.toByteArray()))
            val dir = kotlin.io.path.createTempDirectory("bloxforge_par_test").toFile().apply { deleteOnExit() }
            val ctx = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
                override fun getFilesDir(): File = dir
            }
            val mgr = RbxAssetManager(ctx, concurrency = 6, baseRetryDelayMs = 1L)
            mgr.assetDeliveryBaseUrl = baseUrl
            mgr.configureAuth("test-cookie", "")

            val job = mgr.preparePlaceAssets(place)
            assertNotNull(job)
            job?.join()

            assertTrue("Expected batch endpoint to be called", batchCalls.get() >= 1)
            assertTrue("Expected concurrent fetches >= 2, got ${maxObservedConcurrency.get()}", maxObservedConcurrency.get() >= 2)
            assertEquals(12, mgr.missSummary.value.succeeded)
            assertEquals(0, mgr.missSummary.value.failed)
            for (id in 5001..5012) {
                assertNotNull("Expected mesh $id decoded", mgr.decodedMeshes["$id"])
            }
            mgr.release()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `transient errors retry with backoff while permanent errors persist in negative cache until expiry`() = runBlocking {
        val attemptsByAsset = ConcurrentHashMap<String, AtomicInteger>()
        val meshPayload = validV1MeshBytes()
        var currentNowMs = 1_000_000L
        val backoffDelays = mutableListOf<Long>()
        var failTransientAs503 = true

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/v1/asset/") { exchange ->
            val query = exchange.requestURI.query ?: ""
            val id = query.substringAfter("id=").substringBefore("&")
            val attempt = attemptsByAsset.getOrPut(id) { AtomicInteger(0) }.incrementAndGet()
            when (id) {
                "6001" -> {
                    if (attempt <= 2) {
                        exchange.sendResponseHeaders(503, -1)
                        exchange.close()
                    } else {
                        exchange.sendResponseHeaders(200, meshPayload.size.toLong())
                        exchange.responseBody.use { it.write(meshPayload) }
                    }
                }
                "6002" -> {
                    if (attempt == 1) {
                        exchange.responseHeaders.add("Retry-After", "0")
                        exchange.sendResponseHeaders(429, -1)
                        exchange.close()
                    } else {
                        exchange.sendResponseHeaders(200, meshPayload.size.toLong())
                        exchange.responseBody.use { it.write(meshPayload) }
                    }
                }
                "6003" -> {
                    exchange.sendResponseHeaders(404, -1)
                    exchange.close()
                }
                "6004" -> {
                    if (failTransientAs503) {
                        exchange.sendResponseHeaders(500, -1)
                        exchange.close()
                    } else {
                        exchange.sendResponseHeaders(200, meshPayload.size.toLong())
                        exchange.responseBody.use { it.write(meshPayload) }
                    }
                }
                else -> {
                    exchange.sendResponseHeaders(404, -1)
                    exchange.close()
                }
            }
        }
        server.start()

        try {
            val xml = """
                <roblox version="4">
                  <Item class="Workspace">
                    <Properties><string name="Name">Workspace</string></Properties>
                    <Item class="MeshPart"><Properties><string name="Name">P1</string><string name="MeshId">rbxassetid://6001</string></Properties></Item>
                    <Item class="MeshPart"><Properties><string name="Name">P2</string><string name="MeshId">rbxassetid://6002</string></Properties></Item>
                    <Item class="MeshPart"><Properties><string name="Name">P3</string><string name="MeshId">rbxassetid://6003</string></Properties></Item>
                    <Item class="MeshPart"><Properties><string name="Name">P4</string><string name="MeshId">rbxassetid://6004</string></Properties></Item>
                  </Item>
                </roblox>
            """.trimIndent()
            val place = RbxPlaceLoader.load("retry_test", "Retry", ByteArrayInputStream(xml.toByteArray()))
            val dir = kotlin.io.path.createTempDirectory("bloxforge_neg_test").toFile().apply { deleteOnExit() }
            val ctx = object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
                override fun getFilesDir(): File = dir
            }

            val mgr = RbxAssetManager(
                context = ctx,
                concurrency = 2,
                maxTransientRetries = 3,
                baseRetryDelayMs = 10L,
                nowMsProvider = { currentNowMs },
                sleeper = { d -> synchronized(backoffDelays) { backoffDelays.add(d) } }
            )
            mgr.assetDeliveryBaseUrl = baseUrl
            mgr.configureAuth("test-cookie", "")
            mgr.enableBatchResolution = false

            mgr.preparePlaceAssets(place)?.join()

            assertNotNull("6001 should succeed after 503 retries", mgr.decodedMeshes["6001"])
            assertEquals(3, attemptsByAsset["6001"]?.get())
            assertNotNull("6002 should succeed after 429 retry", mgr.decodedMeshes["6002"])
            assertEquals(2, attemptsByAsset["6002"]?.get())
            assertTrue("Expected exponential backoff delays recorded: $backoffDelays", backoffDelays.contains(10L) && backoffDelays.contains(20L))

            // 6003 (404) must NOT be retried and MUST be in persistent negative cache
            assertEquals(1, attemptsByAsset["6003"]?.get())
            assertTrue(mgr.isNegativelyCached("6003"))
            assertEquals("HTTP 404", mgr.failureReasons["6003"])

            // 6004 (500) exhausted retries (1 initial + 3 retries = 4 attempts) and must NOT be in negative cache
            assertEquals(4, attemptsByAsset["6004"]?.get())
            assertFalse(mgr.isNegativelyCached("6004"))
            assertEquals("HTTP 500", mgr.failureReasons["6004"])

            // Recover server for 6004 and invoke retryTransientFailures()
            failTransientAs503 = false
            mgr.retryTransientFailures()?.join()
            assertNotNull("6004 should succeed after transient retry", mgr.decodedMeshes["6004"])
            // 6003 must still NOT have been retried because it is negatively cached
            assertEquals(1, attemptsByAsset["6003"]?.get())

            // Recreate manager against same disk dir to verify negative cache persists across restarts
            val mgr2 = RbxAssetManager(
                context = ctx,
                nowMsProvider = { currentNowMs },
                sleeper = {}
            )
            mgr2.assetDeliveryBaseUrl = baseUrl
            mgr2.configureAuth("test-cookie", "")
            mgr2.enableBatchResolution = false
            assertTrue(mgr2.isNegativelyCached("6003"))
            mgr2.preparePlaceAssets(place)?.join()
            assertEquals(1, attemptsByAsset["6003"]?.get())

            // Advance clock beyond 24h TTL -> negative cache expires and network call runs again
            currentNowMs += 25L * 60L * 60L * 1000L
            assertFalse(mgr2.isNegativelyCached("6003"))
            mgr2.configureAuth("new-cookie", "")
            mgr2.preparePlaceAssets(place)?.join()
            assertEquals(2, attemptsByAsset["6003"]?.get())

            assertEquals(FailureKind.TRANSIENT, mgr2.classifyHttpStatus(429))
            assertEquals(FailureKind.TRANSIENT, mgr2.classifyHttpStatus(502))
            assertEquals(FailureKind.PERMANENT, mgr2.classifyHttpStatus(403))
            assertEquals(FailureKind.PERMANENT, mgr2.classifyHttpStatus(404))

            mgr.release()
            mgr2.release()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `texture decode cap scales with graphics quality tier and upgrades when quality increases`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr = RbxAssetManager(ctx)
        mgr.backgroundTextureCompression = true
        mgr.clearCache()

        val largePng = makePngBytes(1024, 1024, withAlpha = false)

        // LOW tier caps at <= 256px
        mgr.setGraphicsQuality(GraphicsQuality.LOW)
        assertEquals(256, mgr.maxTextureDimForQuality())
        assertTrue(mgr.recordDecodeOrFailure("9001", largePng))
        val lowBmp = mgr.decodedBitmaps["9001"]
        assertNotNull(lowBmp)
        assertTrue("LOW tier should downsample 1024->256, got ${lowBmp!!.width}x${lowBmp.height}", lowBmp.width <= 256 && lowBmp.height <= 256)
        val lowPrep = mgr.preparedTextures["9001"]
        assertNotNull(lowPrep)
        assertEquals(Etc2Compressor.GL_COMPRESSED_RGB8_ETC2, lowPrep!!.compressedFormat)

        // MEDIUM tier caps at <= 512px
        mgr.setGraphicsQuality(GraphicsQuality.MEDIUM)
        assertEquals(512, mgr.maxTextureDimForQuality())
        assertTrue(mgr.recordDecodeOrFailure("9002", largePng))
        val medBmp = mgr.decodedBitmaps["9002"]
        assertNotNull(medBmp)
        assertTrue("MEDIUM tier should cap at 512, got ${medBmp!!.width}", medBmp.width in 257..512)

        // HIGH tier allows up to 1024px and invalidates lower-res cached entries for re-decode
        val genBefore = mgr.textureQualityGeneration
        mgr.setGraphicsQuality(GraphicsQuality.HIGH)
        assertEquals(1024, mgr.maxTextureDimForQuality())
        assertTrue("Expected quality generation increment on upgrade", mgr.textureQualityGeneration > genBefore)
        assertNull("Lower-res 9001 should be invalidated for upgrade", mgr.decodedBitmaps["9001"])

        assertTrue(mgr.recordDecodeOrFailure("9003", largePng))
        val highBmp = mgr.decodedBitmaps["9003"]
        assertNotNull(highBmp)
        assertEquals(1024, highBmp!!.width)
        assertEquals(1024, highBmp.height)

        mgr.release()
    }

    @Test
    fun `bitmap lru cache enforces byte budget and evicts least recently used`() {
        val lru = BitmapLruCache(maxBytes = 1024L * 1024L)
        val b1 = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val b2 = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val b3 = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val b4 = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val b5 = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)

        lru["1"] = b1
        lru["2"] = b2
        lru["3"] = b3
        lru["4"] = b4
        assertEquals(4, lru.size)

        assertNotNull(lru["1"])
        lru["5"] = b5

        assertEquals(4, lru.size)
        assertNotNull("Recently accessed bitmap 1 should remain", lru["1"])
        assertNull("Least recently used bitmap 2 should be evicted", lru["2"])
        assertEquals(1L, lru.evictionCount)

        lru.clear(recycleBitmaps = true)
    }
}
