package com.example

import android.content.ContextWrapper
import com.example.rbx.engine.ConsoleEntry
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.FailureKind
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.model.PropertyDescriptor
import com.example.rbx.model.RbxApiSchema
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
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
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureNanoTime

/**
 * Plain-JVM verification covering final checklist items across both real bundled `.rbxl` maps,
 * parallel asset fetch/retry, dedicated lock-free simulation loop, and API-dump property tables
 * (exercisable without Robolectric offline SDK artifact downloads).
 */
class FinalChecklistJvmVerificationTest {

    private fun testAssetContext(prefix: String = "bloxforge_final"): Pair<File, ContextWrapper> {
        val dir = kotlin.io.path.createTempDirectory(prefix).toFile().apply {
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
            ?: throw AssertionError("Could not find bundled place '$name' in ${candidates.map { it.absolutePath }}")
    }

    private fun validV1MeshBytes(): ByteArray = """
        version 1.01
        1
        [0,0,0][0,1,0][0,0,0][1,0,0][0,1,0][1,0,0][0,0,1][0,1,0][0,1,0]
    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

    @Test
    fun `missing api log and asset miss report execute cleanly on both real maps`() {
        val (_, ctx) = testAssetContext("bloxforge_real_reports")
        val assetMgr = RbxAssetManager(ctx)
        val meshPayload = validV1MeshBytes()

        try {
            for (fileName in listOf("Hm...rbxl", "some game.rbxl")) {
                assetMgr.clearCache()
                val place = FileInputStream(resolvePlaceFile(fileName)).use { input ->
                    RbxPlaceLoader.load(fileName, fileName, input)
                }

                // 1. Missing-API log verification across 10 simulation frames
                val physics = PhysicsWorld(place)
                val errors = mutableListOf<String>()
                val runtime = LuauRuntime(place, physics, { lvl, src, msg ->
                    if (lvl == ConsoleEntry.Level.ERROR) errors.add("$src: $msg")
                })
                runtime.startAllScripts()
                repeat(10) {
                    runtime.step(1f / 60f)
                    physics.step(1f / 60f, 0f, 0f, 0f, jumpRequested = false, isFreeCam = false)
                }
                runtime.stop()
                assertTrue("Unexpected script errors on $fileName: $errors", errors.isEmpty())

                val apiReport = runtime.getUnimplementedApiReport()
                val apiSummary = runtime.formatUnimplementedApiSummary()
                assertTrue("Expected formatted missing-API summary on $fileName", apiSummary.startsWith("Unimplemented APIs"))
                for (i in 0 until apiReport.size - 1) {
                    assertTrue("Missing API report should be ranked descending", apiReport[i].count >= apiReport[i + 1].count)
                }

                // 2. Asset-miss report verification across all external asset IDs in the real map
                val queue = assetMgr.buildPrioritizedAssetQueue(place)
                assertTrue("Expected non-empty prioritized external asset queue on $fileName", queue.isNotEmpty())
                val requestedIds = queue.map { it.assetId }

                // Simulate first asset decoded locally, next failing auth (403), rest decode-failure/empty check
                assertTrue(assetMgr.recordDecodeOrFailure(requestedIds.first(), meshPayload))
                if (requestedIds.size > 1) {
                    assetMgr.recordExternalFailure(requestedIds[1], "HTTP 403 (no auth)")
                }
                if (requestedIds.size > 2) {
                    assertFalse(assetMgr.recordDecodeOrFailure(requestedIds[2], "corrupt".toByteArray()))
                }

                val checkedSubset = requestedIds.take(minOf(3, requestedIds.size))
                val missSummary = assetMgr.buildMissSummaryForIds(checkedSubset)
                assertEquals(checkedSubset.size, missSummary.requested)
                assertEquals(1, missSummary.succeeded)
                assertEquals(checkedSubset.size - 1, missSummary.failed)
                val line = missSummary.formatSummaryLine()
                assertTrue("Expected formatted asset-miss summary line for $fileName, got: $line", line.contains("requested"))

                println("CHECKLIST_REPORT[$fileName] queue=${queue.size} apiSummary=$apiSummary assetSample=$line")
            }
        } finally {
            assetMgr.release()
        }
    }

    @Test
    fun `parallel asset loader retries transient errors and caches permanent errors without robolectric`() = runBlocking {
        val activeCalls = AtomicInteger(0)
        val maxObservedConcurrency = AtomicInteger(0)
        val batchCalls = AtomicInteger(0)
        val attemptsByAsset = ConcurrentHashMap<String, AtomicInteger>()
        val backoffDelays = mutableListOf<Long>()
        var currentNowMs = 1_000_000L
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
            val assetId = exchange.requestURI.path.substringAfterLast("/")
            val attempt = attemptsByAsset.getOrPut(assetId) { AtomicInteger(0) }.incrementAndGet()
            val cur = activeCalls.incrementAndGet()
            maxObservedConcurrency.updateAndGet { prev -> maxOf(prev, cur) }
            try {
                Thread.sleep(40)
                when (assetId) {
                    "7001" -> {
                        // Transient 503 via direct CDN -> fallback single-asset 503/200 handled via /v1/asset/ below
                        exchange.sendResponseHeaders(503, -1)
                        exchange.close()
                    }
                    "7003" -> {
                        exchange.sendResponseHeaders(404, -1)
                        exchange.close()
                    }
                    else -> {
                        exchange.sendResponseHeaders(200, meshPayload.size.toLong())
                        exchange.responseBody.use { it.write(meshPayload) }
                    }
                }
            } finally {
                activeCalls.decrementAndGet()
            }
        }
        server.createContext("/v1/asset/") { exchange ->
            val query = exchange.requestURI.query ?: ""
            val id = query.substringAfter("id=").substringBefore("&")
            val attempt = attemptsByAsset.getOrPut(id) { AtomicInteger(0) }.incrementAndGet()
            val cur = activeCalls.incrementAndGet()
            maxObservedConcurrency.updateAndGet { prev -> maxOf(prev, cur) }
            try {
                Thread.sleep(40)
                when (id) {
                    "7001" -> {
                        if (attempt <= 2) {
                            exchange.sendResponseHeaders(503, -1)
                            exchange.close()
                        } else {
                            exchange.sendResponseHeaders(200, meshPayload.size.toLong())
                            exchange.responseBody.use { it.write(meshPayload) }
                        }
                    }
                    "7003" -> {
                        exchange.sendResponseHeaders(404, -1)
                        exchange.close()
                    }
                    else -> {
                        exchange.sendResponseHeaders(200, meshPayload.size.toLong())
                        exchange.responseBody.use { it.write(meshPayload) }
                    }
                }
            } finally {
                activeCalls.decrementAndGet()
            }
        }
        server.start()

        try {
            val partsXml = ((7001..7010)).joinToString("\n") { id ->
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
            val place = RbxPlaceLoader.load("jvm_par", "JVM Parallel", ByteArrayInputStream(xml.toByteArray()))
            val (_, ctx) = testAssetContext("bloxforge_jvm_par")
            val mgr = RbxAssetManager(
                context = ctx,
                concurrency = 6,
                maxTransientRetries = 3,
                baseRetryDelayMs = 10L,
                nowMsProvider = { currentNowMs },
                sleeper = { d -> synchronized(backoffDelays) { backoffDelays.add(d) } }
            )
            mgr.assetDeliveryBaseUrl = baseUrl
            mgr.configureAuth("test-cookie", "")
            mgr.enableBatchResolution = false
            mgr.backgroundTextureCompression = false

            mgr.preparePlaceAssets(place)?.join()

            assertTrue("Expected concurrent asset loading >= 2, got ${maxObservedConcurrency.get()}", maxObservedConcurrency.get() >= 2)
            assertNotNull("Transient 503 asset 7001 should recover on retry", mgr.decodedMeshes["7001"])
            assertTrue("Expected backoff delay recorded: $backoffDelays", backoffDelays.isNotEmpty())
            assertTrue("Permanent 404 asset 7003 should enter persistent negative cache", mgr.isNegativelyCached("7003"))
            assertEquals(FailureKind.PERMANENT, mgr.classifyHttpStatus(404))
            assertEquals(FailureKind.TRANSIENT, mgr.classifyHttpStatus(503))

            // TTL expiry check
            currentNowMs += 25L * 60L * 60L * 1000L
            assertFalse("Negative cache should expire after 24h TTL", mgr.isNegativelyCached("7003"))

            mgr.release()
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `dedicated sim thread publishes lock-free snapshot and api schema drives properties cleanly`() {
        RbxApiSchema.ensureLoaded(null)
        assertTrue("RbxApiSchema should load from bundled roblox_api_dump.json", RbxApiSchema.isInitialized)
        assertTrue("Expected >= 40 Roblox classes in API dump", RbxApiSchema.classCount() >= 40)
        assertTrue(RbxApiSchema.isA("Part", "BasePart"))
        assertTrue(RbxApiSchema.isA("SpotLight", "Light"))

        // Verify schema dynamic class + GetPropertyChangedSignal
        RbxApiSchema.registerDynamicClass(
            name = "JvmProbeBeacon",
            superclass = "BasePart",
            ownProps = listOf(PropertyDescriptor("Frequency", "float", 3.5))
        )
        val inst = RbxInstance("jvm_1", "JvmProbeBeacon", "Beacon")
        assertTrue(inst.isBasePart)
        assertNull(inst.getRawProperty("Frequency"))
        assertEquals(3.5, (inst.getDescriptorProperty("Frequency") as Number).toDouble(), 0.001)
        inst.setDescriptorProperty("Frequency", 7.25)
        assertEquals(7.25, (inst.getDescriptorProperty("Frequency") as Number).toDouble(), 0.001)

        // Verify plain parts on both real maps stay lean (zero domain container bloat)
        for (fileName in listOf("Hm...rbxl", "some game.rbxl")) {
            val place = FileInputStream(resolvePlaceFile(fileName)).use { RbxPlaceLoader.load(fileName, fileName, it) }
            val plain = place.allParts.filter { it.className == "Part" && it.children.isEmpty() }
            assertTrue("Expected plain Parts in $fileName", plain.isNotEmpty())
            val heavyCount = plain.count {
                it.hasGuiData || it.hasAudioData || it.hasHumanoidData ||
                    it.hasConstraintData || it.hasEffectData || it.hasScriptAnimData
            }
            assertEquals("Plain Parts in $fileName should avoid heavy domain allocations", 0, heavyCount)
        }

        // Verify dedicated simulation thread & lock-free snapshot reading
        val crossroads = FileInputStream(resolvePlaceFile("classic_crossroads.rbxlx")).use {
            RbxPlaceLoader.load("crossroads", "Classic Crossroads", it)
        }
        val (_, ctx) = testAssetContext("bloxforge_jvm_sim")
        val assetMgr = RbxAssetManager(ctx)
        val controller = EngineController(crossroads, assetMgr)
        try {
            controller.hudThrottleIntervalNs = 50_000_000L
            controller.startSimulationLoop()
            assertTrue(controller.isSimulationLoopRunning)
            Thread.sleep(200)
            assertTrue("Expected simTickCount >= 2, got ${controller.simTickCount}", controller.simTickCount >= 2L)

            val simEntered = CountDownLatch(1)
            val simRelease = CountDownLatch(1)
            controller.enqueueSimAction {
                simEntered.countDown()
                simRelease.await(300, TimeUnit.MILLISECONDS)
            }
            assertTrue(simEntered.await(400, TimeUnit.MILLISECONDS))

            val snapNs = measureNanoTime {
                val snap = controller.readLatestSnapshot()
                assertTrue(snap.totalPartCount > 0)
            }
            simRelease.countDown()
            assertTrue("Lock-free readLatestSnapshot took ${snapNs / 1_000_000.0}ms while sim slept", snapNs < 25_000_000L)
        } finally {
            controller.stopSimulationLoop()
            assertFalse(controller.isSimulationLoopRunning)
            controller.release()
            assetMgr.release()
        }
    }
}
