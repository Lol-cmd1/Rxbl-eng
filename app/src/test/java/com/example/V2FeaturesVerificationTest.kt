package com.example

import android.content.ContextWrapper
import android.graphics.Bitmap
import com.example.rbx.engine.AssetAuthMode
import com.example.rbx.engine.AssetStore
import com.example.rbx.engine.AudioDspMixer
import com.example.rbx.engine.CharacterRigBuilder
import com.example.rbx.engine.CrashLogger
import com.example.rbx.engine.DiagLog
import com.example.rbx.engine.FailureKind
import com.example.rbx.engine.GraphicsQuality
import com.example.rbx.engine.MemoryProfile
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.engine.RbxAudioEngine
import com.example.rbx.engine.RbxContentResolver
import com.example.rbx.engine.SpatialAudioSourceSnapshot
import com.example.rbx.engine.UnimplementedApiStat
import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DdsDecoder
import com.example.rbx.parser.RbxlBinaryParser
import com.example.rbx.parser.RbxPlaceLoader
import com.example.rbx.parser.RobloxMeshDecoder
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class V2FeaturesVerificationTest {

    private fun testContext(prefix: String = "bloxforge_v2"): Pair<File, ContextWrapper> {
        val root = kotlin.io.path.createTempDirectory(prefix).toFile().apply { deleteOnExit() }
        val cache = File(root, "cache").apply { mkdirs() }
        val ext = File(root, "ext").apply { mkdirs() }
        val ctx = object : ContextWrapper(null) {
            override fun getFilesDir(): File = root
            override fun getCacheDir(): File = cache
            override fun getExternalFilesDir(type: String?): File = ext
            override fun getSystemService(name: String): Any? = null
        }
        return root to ctx
    }

    private fun validV1MeshBytes(): ByteArray = """
        version 1.01
        1
        [0,0,0][0,1,0][0,0,0][1,0,0][0,1,0][1,0,0][0,0,1][0,1,0][0,1,0]
    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

    private fun minimalPngBytes(): ByteArray = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    )

    // ==================== PART A: Open Cloud API Key + Cookie + Test Connection ====================

    @Test
    fun `open cloud api key sends x-api-key only to api host, never to cdn, and skips unauth requests`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val meshPayload = validV1MeshBytes()
        val unauthCalls = AtomicInteger(0)
        val openCloudCalls = AtomicInteger(0)
        var cdnSawAuthHeader = false
        val rateLimitAttempts = AtomicInteger(0)

        server.createContext("/asset-delivery-api/v1/assetId/") { ex ->
            openCloudCalls.incrementAndGet()
            val apiKey = ex.requestHeaders.getFirst("x-api-key")
            val cookie = ex.requestHeaders.getFirst("Cookie")
            if (apiKey.isNullOrBlank()) {
                unauthCalls.incrementAndGet()
                ex.sendResponseHeaders(401, -1)
                ex.close()
                return@createContext
            }
            assertNull("API key mode must not send Cookie to Open Cloud", cookie)
            val id = ex.requestURI.path.substringAfterLast('/')
            if (id == "42900" && rateLimitAttempts.incrementAndGet() == 1) {
                ex.responseHeaders.add("Retry-After", "0")
                ex.sendResponseHeaders(429, -1)
                ex.close()
                return@createContext
            }
            if (id == "40300") {
                ex.sendResponseHeaders(403, -1)
                ex.close()
                return@createContext
            }
            val body = """{"location":"$baseUrl/cdn/blob/$id"}""".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }

        server.createContext("/cdn/blob/") { ex ->
            if (!ex.requestHeaders.getFirst("x-api-key").isNullOrBlank() ||
                !ex.requestHeaders.getFirst("Cookie").isNullOrBlank()
            ) {
                cdnSawAuthHeader = true
            }
            val id = ex.requestURI.path.substringAfterLast('/')
            val data = if (id == "99001") {
                """<roblox version="4"><Item class="Decal"><Properties><Content name="Texture"><url>rbxassetid://99002</url></Content></Properties></Item></roblox>"""
                    .toByteArray(StandardCharsets.UTF_8)
            } else {
                meshPayload
            }
            ex.sendResponseHeaders(200, data.size.toLong())
            ex.responseBody.use { it.write(data) }
        }

        server.createContext("/v1/asset/") { ex ->
            unauthCalls.incrementAndGet()
            ex.sendResponseHeaders(401, -1)
            ex.close()
        }
        server.start()

        try {
            val (_, ctx) = testContext("bloxforge_opencloud")
            val mgr = RbxAssetManager(ctx, concurrency = 2, maxTransientRetries = 2, baseRetryDelayMs = 1L, sleeper = {})
            mgr.openCloudBaseUrl = baseUrl
            mgr.assetDeliveryBaseUrl = baseUrl
            mgr.enableBatchResolution = false

            val xml = """
                <roblox version="4"><Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties>
                  <Item class="MeshPart"><Properties><string name="Name">M1</string><string name="MeshId">rbxassetid://10001</string></Properties></Item>
                  <Item class="MeshPart"><Properties><string name="Name">M2</string><string name="MeshId">rbxassetid://42900</string></Properties></Item>
                  <Item class="MeshPart"><Properties><string name="Name">M3</string><string name="MeshId">rbxassetid://99001</string></Properties></Item>
                </Item>
                </roblox>
            """.trimIndent()
            val place = RbxPlaceLoader.load("oc", "OpenCloud", ByteArrayInputStream(xml.toByteArray()))

            // 1. NONE mode -> 0 HTTP requests
            assertEquals(AssetAuthMode.NONE, mgr.deliveryClient.authMode())
            mgr.preparePlaceAssets(place)?.join()
            assertEquals("No credentials should make zero network requests", 0, unauthCalls.get() + openCloudCalls.get())
            assertNotNull(mgr.credentialWarning.value)

            // No-creds testConnection reports friendly failure without throwing
            val noCredTest = mgr.testConnection("10001")
            assertFalse(noCredTest.ok)

            // 2. API_KEY mode
            mgr.configureAuth("", "secret-opencloud-key-123")
            assertEquals(AssetAuthMode.API_KEY, mgr.deliveryClient.authMode())

            val okTest = mgr.testConnection("10001")
            assertTrue("Expected testConnection success: ${okTest.message}", okTest.ok)

            // 403 testConnection maps cleanly
            val errTest = mgr.testConnection("40300")
            assertFalse(errTest.ok)
            assertEquals(403, errTest.statusCode)

            mgr.preparePlaceAssets(place)?.join()
            assertNotNull("Open Cloud download 10001 should decode mesh", mgr.decodedMeshes["10001"])
            assertNotNull("Open Cloud 429 retry should recover mesh 42900", mgr.decodedMeshes["42900"])
            assertNotNull("1-hop Decal 99001->99002 should decode target mesh", mgr.decodedMeshes["99001"])
            assertFalse("CDN follow-up request must not receive auth headers", cdnSawAuthHeader)
            assertEquals(0, unauthCalls.get())
            mgr.release()
        } finally {
            server.stop(0)
        }
    }

    // ==================== PART B: Permanent AssetStore, Zip-Slip Safety & Roundtrip ====================

    @Test
    fun `asset store migrates legacy bin, cleans tmp, prevents zip slip, and roundtrips uncompressed zip`() {
        val (root, ctx) = testContext("bloxforge_store")
        // Create legacy asset_cache/<id>.bin and stray .tmp before constructing AssetStore
        val legacyDir = File(root, "asset_cache").apply { mkdirs() }
        val mesh = validV1MeshBytes()
        File(legacyDir, "123456.bin").writeBytes(mesh)
        File(root, "asset_store").apply { mkdirs() }.let { storeDir ->
            File(storeDir, "999999.mesh.tmp").writeText("partial")
        }

        val store = AssetStore(root)
        val migrated = store.findStoredFile("123456")
        assertNotNull("Legacy .bin file should migrate to asset_store/", migrated)
        assertEquals("123456.mesh", migrated!!.name)
        assertFalse("Stray .tmp file should be pruned", File(root, "asset_store/999999.mesh.tmp").exists())
        assertTrue(store.hasLocalOrStored("123456"))

        // Export stored assets to uncompressed ZIP
        val exportedZip = ByteArrayOutputStream()
        val exportedCount = store.exportStoredAssetsZip(exportedZip)
        assertEquals(1, exportedCount)

        // Build a crafted ZIP with a zip-slip entry + valid local asset overrides
        val evilZipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("../../etc/passwd"))
                zos.write("bad".toByteArray())
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("subfolder/777888.mesh"))
                zos.write(mesh)
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("readme.txt"))
                zos.write("ignore me".toByteArray())
                zos.closeEntry()
            }
        }.toByteArray()

        val bulkRes = store.importLocalAssetsZip(ByteArrayInputStream(evilZipBytes))
        assertEquals(1, bulkRes.importedCount)
        assertEquals(listOf("777888"), bulkRes.importedAssetIds)
        assertTrue("Zip-slip entry must not escape filesDir", !File(root.parentFile, "etc/passwd").exists())
        assertNotNull(store.findLocalFile("777888"))

        // Verify exported stored ZIP contains 123456.mesh with STORED (uncompressed) method
        ZipInputStream(ByteArrayInputStream(exportedZip.toByteArray())).use { zis ->
            val e = zis.nextEntry
            assertNotNull(e)
            assertEquals("123456.mesh", e!!.name)
            assertEquals(ZipEntry.STORED, e.method)
        }

        // clearCache() preserves stored files; deleteDownloadedAssets() removes stored files only
        val mgr = RbxAssetManager(ctx)
        mgr.clearCache()
        assertNotNull(store.findStoredFile("123456"))
        assertNotNull(store.findLocalFile("777888"))

        val deleted = mgr.deleteDownloadedAssets()
        assertEquals(1, deleted)
        assertNull(store.findStoredFile("123456"))
        assertNotNull("User local overrides must survive deleteDownloadedAssets()", store.findLocalFile("777888"))
        mgr.release()
    }

    // ==================== PART C: Place Inventory & Bulk Downloader ====================

    @Test
    fun `place inventory counts stored vs missing and bulk downloader supports cancellation and resume`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = Executors.newCachedThreadPool()
        val baseUrl = "http://127.0.0.1:${server.address.port}"
        val mesh = validV1MeshBytes()
        val fetchedIds = java.util.Collections.synchronizedSet(HashSet<String>())

        server.createContext("/asset-delivery-api/v1/assetId/") { ex ->
            val id = ex.requestURI.path.substringAfterLast('/')
            fetchedIds.add(id)
            if (id == "8004") {
                ex.sendResponseHeaders(404, -1)
                ex.close()
                return@createContext
            }
            val body = """{"location":"$baseUrl/cdn/$id"}""".toByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/cdn/") { ex ->
            ex.sendResponseHeaders(200, mesh.size.toLong())
            ex.responseBody.use { it.write(mesh) }
        }
        server.start()

        try {
            val (_, ctx) = testContext("bloxforge_bulk")
            val mgr = RbxAssetManager(ctx, concurrency = 1, maxTransientRetries = 0, sleeper = {})
            mgr.openCloudBaseUrl = baseUrl
            mgr.configureAuth("", "key-abc")

            // Pre-store 8001 so it is skipped by downloader
            mgr.assetStore.putStoredAsset("8001", mesh)

            val xml = """
                <roblox version="4"><Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties>
                  <Item class="MeshPart"><Properties><string name="Name">A</string><string name="MeshId">rbxassetid://8001</string></Properties></Item>
                  <Item class="MeshPart"><Properties><string name="Name">B</string><string name="MeshId">rbxassetid://8002</string></Properties></Item>
                  <Item class="MeshPart"><Properties><string name="Name">C</string><string name="MeshId">rbxassetid://8003</string></Properties></Item>
                  <Item class="MeshPart"><Properties><string name="Name">D</string><string name="MeshId">rbxassetid://8004</string></Properties></Item>
                </Item>
                </roblox>
            """.trimIndent()
            val place = RbxPlaceLoader.load("p_bulk", "BulkPlace", ByteArrayInputStream(xml.toByteArray()))

            val invBefore = mgr.computePlaceAssetInventory(place)
            assertEquals(4, invBefore.needed)
            assertEquals(1, invBefore.stored)
            assertEquals(3, invBefore.missing)

            // Wi-Fi disconnected blocks download cleanly
            mgr.wifiConnectedProvider = { false }
            mgr.downloadMissingAssets("p_bulk", place, wifiOnly = true).join()
            assertEquals("Waiting for Wi-Fi connection", mgr.bulkDownload.value.stoppedReason)
            assertEquals(0, fetchedIds.size)

            // Enable Wi-Fi and download missing
            mgr.wifiConnectedProvider = { true }
            mgr.downloadMissingAssets("p_bulk", place, wifiOnly = true).join()
            assertFalse("Already-stored 8001 must not be re-fetched", fetchedIds.contains("8001"))
            assertTrue(fetchedIds.contains("8002"))
            assertTrue(fetchedIds.contains("8003"))
            assertTrue(mgr.isNegativelyCached("8004"))

            val invAfter = mgr.computePlaceAssetInventory(place)
            assertEquals(3, invAfter.stored)
            assertEquals(1, invAfter.missing)

            val summary = mgr.buildMissSummaryForIds(invAfter.neededIds)
            assertEquals(3, summary.succeeded)
            assertEquals(1, summary.failed)
            assertEquals(listOf("8004"), summary.failedIds)

            // Second run skips both stored AND negative-cached 8004 -> 0 new network calls
            fetchedIds.clear()
            mgr.downloadMissingAssets("p_bulk", place, wifiOnly = true).join()
            assertEquals(0, fetchedIds.size)
            mgr.release()
        } finally {
            server.stop(0)
        }
    }

    // ==================== TASK 1 & TASK 2: Diagnostics, CrashLogger, OOM Safety, hasBoneChild ====================

    @Test
    fun `diaglog ring buffer rate limiting, crashlogger pruning, oom preservation, and hasBoneChild work`() {
        DiagLog.clear()
        for (i in 1..250) {
            DiagLog.info("Test", "msg $i")
        }
        val lines = DiagLog.dumpLast(200)
        assertEquals(200, lines.size)
        assertTrue(lines.first().contains("msg 51"))
        assertTrue(lines.last().contains("msg 250"))

        var now = 1_000L
        assertTrue(DiagLog.logRateLimited("sig1", DiagLog.Severity.WARN, "GL", "draw err", null, 5_000L, now))
        now += 1_000L
        assertFalse(DiagLog.logRateLimited("sig1", DiagLog.Severity.WARN, "GL", "draw err", null, 5_000L, now))
        now += 6_000L
        assertTrue(DiagLog.logRateLimited("sig1", DiagLog.Severity.WARN, "GL", "draw err", null, 5_000L, now))

        val (root, ctx) = testContext("bloxforge_crash")
        CrashLogger.currentPlaceName = "Crossroads"
        CrashLogger.currentGraphicsTier = "Low"
        for (i in 1..7) {
            CrashLogger.writeCrashReport(
                filesDir = root,
                threadName = "main",
                throwable = IllegalStateException("Boom $i"),
                memoryClassMb = 128,
                isLowRam = true,
                deviceModel = "TestPhone",
                androidVersion = "Android 13",
                nowMs = 1_700_000_000_000L + i * 100L
            )
        }
        val crashFiles = CrashLogger.crashDir(root).listFiles { f -> f.name.endsWith(".txt") } ?: emptyArray()
        assertEquals("Should retain at most 5 crash files", 5, crashFiles.size)
        val report = CrashLogger.buildDiagnosticsReport(
            context = ctx,
            assetMissSummary = com.example.rbx.engine.AssetMissSummary(10, 8, 2),
            unimplementedApis = listOf(UnimplementedApiStat("Foo:Bar", 3, "Main", 12)),
            storeStatsText = "stored=5"
        )
        assertTrue(report.contains("Crossroads"))
        assertTrue(report.contains("Foo:Bar"))
        assertTrue(report.contains("Boom 7"))

        // Task 2: OOM in bitmap decoder preserves stored bytes and avoids negative cache
        val mgr = RbxAssetManager(ctx)
        mgr.bitmapDecoderOverride = { _, _, _ -> throw OutOfMemoryError("Simulated OOM") }
        val ok = mgr.recordDecodeOrFailure("55501", minimalPngBytes())
        assertFalse(ok)
        assertNotNull("Stored file must be preserved on OOM", mgr.assetStore.findStoredFile("55501"))
        assertFalse("OOM must not trigger permanent negative cache", mgr.isNegativelyCached("55501"))
        assertEquals("Out of memory", mgr.failureReasons["55501"])

        // Bad FileMesh version returns UNSUPPORTED outcome cleanly
        val badMesh = RobloxMeshDecoder.decodeFileMeshWithOutcome("version 99.0\n".toByteArray())
        assertNull(badMesh.mesh)
        assertEquals(com.example.rbx.engine.DecodeStatus.UNSUPPORTED, badMesh.errorKind)

        // RbxInstance.hasBoneChild O(1) maintenance
        val meshPart = RbxInstance("mp", "MeshPart", "SkinnedPart")
        assertFalse(meshPart.hasBoneChild)
        val bone = RbxInstance("bn", "Bone", "RootBone")
        meshPart.addChild(bone)
        assertTrue(meshPart.hasBoneChild)
        assertTrue(meshPart.removeChild(bone))
        assertFalse(meshPart.hasBoneChild)
        meshPart.addChild(bone)
        assertTrue(meshPart.hasBoneChild)
        meshPart.clearChildren()
        assertFalse(meshPart.hasBoneChild)
        mgr.release()
    }

    // ==================== TASK 3 & TASK 4: RbxContentResolver, DdsDecoder, Avatar Meshes ====================

    @Test
    fun `content resolver resolves zip and directory uris, rejects traversal, parses fonts, and rigs avatar face and meshes`() {
        val (root, ctx) = testContext("bloxforge_content")
        val extContent = File(root, "ext/content").apply { mkdirs() }
        val faceFile = File(extContent, "textures/face.png").apply {
            parentFile?.mkdirs()
            writeBytes(minimalPngBytes())
        }
        val meshBytes = validV1MeshBytes()
        File(extContent, "avatar/heads/head.mesh").apply {
            parentFile?.mkdirs()
            writeBytes(meshBytes)
        }
        val fontDir = File(extContent, "fonts/families").apply { mkdirs() }
        val ttfDir = File(extContent, "fonts").apply { mkdirs() }
        File(ttfDir, "SourceSansPro-Bold.ttf").writeBytes(byteArrayOf(0, 1, 0, 0, 1, 2, 3, 4))
        File(fontDir, "SourceSansPro.json").writeText(
            """
            {
              "name": "SourceSansPro",
              "faces": [
                {"name": "Regular", "weight": 400, "style": "normal", "assetId": "rbxasset://fonts/SourceSansPro-Bold.ttf"},
                {"name": "Bold", "weight": 700, "style": "normal", "assetId": "rbxasset://fonts/SourceSansPro-Bold.ttf"}
              ]
            }
            """.trimIndent()
        )

        val resolver = RbxContentResolver(root, File(root, "cache"), File(root, "ext"))
        assertTrue(resolver.hasContent())
        assertEquals(faceFile.length(), resolver.readBytes("rbxasset://Textures\\Face.png")?.size?.toLong())
        assertNull("Path traversal must be rejected", resolver.open("rbxasset://../../etc/passwd"))
        assertNull("Normalized absolute paths must be rejected", RbxContentResolver.normalizeContentRelativePath("rbxasset:///etc/passwd"))

        val resolvedFont = resolver.resolveGuiFontFile("rbxasset://fonts/families/SourceSansPro.json", "", 700, false)
        assertNotNull(resolvedFont)
        assertTrue(resolvedFont!!.exists())

        // CharacterRigBuilder attaches face + avatar meshes when contentResolver has content, and skips without content
        val emptyPlace = RbxPlaceLoader.load(
            "c1", "CharTest",
            ByteArrayInputStream("""<roblox version="4"><Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties></Item></roblox>""".toByteArray())
        )
        val rigWithContent = CharacterRigBuilder.buildOrCloneRig(
            place = emptyPlace,
            rigType = AvatarRigType.R6,
            playerName = "Player1",
            rootCf = CFrame(Vec3(0f, 5f, 0f)),
            contentResolver = resolver
        )
        val faceDecal = rigWithContent.headPart.findFirstChildOfClass("Decal")
        assertNotNull("Expected Head Decal face attached when textures/face.png exists", faceDecal)
        assertEquals("rbxasset://textures/face.png", faceDecal!!.textureId)
        val headSpecialMesh = rigWithContent.headPart.findFirstChildOfClass("SpecialMesh")
        assertNotNull("Expected avatar head.mesh SpecialMesh attached", headSpecialMesh)
        assertTrue(headSpecialMesh!!.meshId.startsWith("rbxasset://"))

        // Without content -> geometric head mesh fallback remains
        val resolverEmpty = RbxContentResolver(File(root, "empty_files"), File(root, "empty_cache"), null)
        val rigWithoutContent = CharacterRigBuilder.buildOrCloneRig(
            place = emptyPlace,
            rigType = AvatarRigType.R6,
            playerName = "Player1",
            rootCf = CFrame(Vec3(0f, 5f, 0f)),
            contentResolver = resolverEmpty
        )
        assertEquals("", rigWithoutContent.headPart.findFirstChildOfClass("Decal")?.textureId ?: "")
        assertNull(rigWithoutContent.headPart.findFirstChildOfClass("SpecialMesh"))

        // ZIP content archive check
        val zipBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("content/textures/sky.png"))
                zos.write(minimalPngBytes())
                zos.closeEntry()
            }
        }.toByteArray()
        val zipRes = resolverEmpty.importZipStream(ByteArrayInputStream(zipBytes))
        assertTrue(zipRes.isSuccess)
        assertNotNull(resolverEmpty.readBytes("rbxasset://textures/sky.png"))
        assertNotNull(resolverEmpty.resolveFile("rbxasset://textures/sky.png"))
        resolverEmpty.close()
        resolver.close()
    }

    @Test
    fun `dds decoder supports rgba, dxt1, dxt3, and dxt5`() {
        fun buildDds(width: Int, height: Int, flags: Int, fourCc: Int, data: ByteArray, rMask: Int = 0, gMask: Int = 0, bMask: Int = 0, aMask: Int = 0): ByteArray {
            val out = ByteArray(128 + data.size)
            val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(0, 0x20534444) // "DDS "
            buf.putInt(4, 124)
            buf.putInt(12, height)
            buf.putInt(16, width)
            buf.putInt(76, 32)
            buf.putInt(80, flags)
            buf.putInt(84, fourCc)
            buf.putInt(88, 32)
            buf.putInt(92, rMask)
            buf.putInt(96, gMask)
            buf.putInt(100, bMask)
            buf.putInt(104, aMask)
            System.arraycopy(data, 0, out, 128, data.size)
            return out
        }

        // Uncompressed 2x2 RGBA (R=0xFF, G=0x20, B=0x40, A=0xCC)
        val rgbaPixels = ByteArray(16)
        for (i in 0 until 4) {
            rgbaPixels[i * 4 + 0] = 0xFF.toByte()
            rgbaPixels[i * 4 + 1] = 0x20
            rgbaPixels[i * 4 + 2] = 0x40
            rgbaPixels[i * 4 + 3] = 0xCC.toByte()
        }
        val rgbaImg = DdsDecoder.decode(
            buildDds(2, 2, flags = 0x41, fourCc = 0, data = rgbaPixels, rMask = 0x000000FF, gMask = 0x0000FF00, bMask = 0x00FF0000, aMask = 0xFF000000.toInt())
        )
        assertNotNull(rgbaImg)
        assertTrue(rgbaImg!!.hasAlpha)
        assertEquals(0xCCFF2040.toInt(), rgbaImg.argbPixels[0])

        // 4x4 DXT1 (pure red block: c0 = 0xF800, c1 = 0xF800, indices = 0)
        val dxt1Block = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0, 0xF800.toShort())
            putShort(2, 0x0000.toShort())
            putInt(4, 0)
        }.array()
        val dxt1Img = DdsDecoder.decode(buildDds(4, 4, flags = 0x4, fourCc = 0x31545844, data = dxt1Block))
        assertNotNull(dxt1Img)
        assertEquals(16, dxt1Img!!.argbPixels.size)
        assertEquals(0xFFFF0000.toInt(), dxt1Img.argbPixels[0])

        // 4x4 DXT3 (alpha nibble = 0xF, red color)
        val dxt3Block = ByteArray(16)
        for (i in 0 until 8) dxt3Block[i] = 0xFF.toByte()
        System.arraycopy(dxt1Block, 0, dxt3Block, 8, 8)
        val dxt3Img = DdsDecoder.decode(buildDds(4, 4, flags = 0x4, fourCc = 0x33545844, data = dxt3Block))
        assertNotNull(dxt3Img)
        assertEquals(0xFFFF0000.toInt(), dxt3Img!!.argbPixels[0])

        // 4x4 DXT5 (a0=0x80, a1=0x80, red color)
        val dxt5Block = ByteArray(16)
        dxt5Block[0] = 0x80.toByte()
        dxt5Block[1] = 0x80.toByte()
        System.arraycopy(dxt1Block, 0, dxt5Block, 8, 8)
        val dxt5Img = DdsDecoder.decode(buildDds(4, 4, flags = 0x4, fourCc = 0x35545844, data = dxt5Block))
        assertNotNull(dxt5Img)
        assertTrue(dxt5Img!!.hasAlpha)
        assertEquals(0x80FF0000.toInt(), dxt5Img.argbPixels[0])
    }

    // ==================== TASK 5: MemoryProfile & Audio Throttling ====================

    @Test
    fun `memory profile selects low tier for low ram phones and audio mixer throttles occlusion raycasts`() {
        val low = MemoryProfile.compute(memoryClassMb = 128, isLowRamDevice = true, totalRamMb = 1900L)
        assertEquals(GraphicsQuality.LOW, low.defaultQuality)
        assertEquals(2, low.downloadConcurrency)
        assertEquals(0.65f, low.renderScaleForQuality(GraphicsQuality.LOW), 0.001f)

        val mid = MemoryProfile.compute(memoryClassMb = 256, isLowRamDevice = false, totalRamMb = 4000L)
        assertEquals(GraphicsQuality.MEDIUM, mid.defaultQuality)
        assertEquals(4, mid.downloadConcurrency)
        assertEquals(0.85f, mid.renderScaleForQuality(GraphicsQuality.MEDIUM), 0.001f)

        val high = MemoryProfile.compute(memoryClassMb = 512, isLowRamDevice = false, totalRamMb = 8192L)
        assertEquals(GraphicsQuality.HIGH, high.defaultQuality)
        assertEquals(6, high.downloadConcurrency)
        assertEquals(1.0f, high.renderScaleForQuality(GraphicsQuality.HIGH), 0.001f)

        // Audio occlusion raycast throttling (~5 Hz = 200ms window) in RbxAudioEngine
        val (_, audioCtx) = testContext("audio_occl")
        val assetMgr = RbxAssetManager(audioCtx)
        val audioEngine = RbxAudioEngine(assetMgr)
        val hostPart = RbxInstance(id = "part_1", className = "Part", name = "Speaker").apply {
            cframe = CFrame(Vec3(0f, 0f, 10f))
        }
        val soundNode = RbxInstance(id = "snd_1", className = "Sound", name = "Voice").apply {
            soundPlaying = true
            soundId = ""
            rollOffMaxDistance = 100f
        }
        hostPart.addChild(soundNode)
        val rayQueries = AtomicInteger(0)
        try {
            repeat(10) {
                audioEngine.syncSounds(
                    sounds = listOf(soundNode),
                    cameraPos = Vec3.ZERO,
                    occlusionCheck = { _, _, _ ->
                        rayQueries.incrementAndGet()
                        0.6f
                    }
                )
            }
            assertEquals("Rapid 60Hz ticks inside 200ms window should perform only 1 occlusion raycast", 1, rayQueries.get())
            Thread.sleep(220L)
            audioEngine.syncSounds(
                sounds = listOf(soundNode),
                cameraPos = Vec3.ZERO,
                occlusionCheck = { _, _, _ ->
                    rayQueries.incrementAndGet()
                    0.6f
                }
            )
            assertEquals("After 200ms expiry, a second occlusion raycast should run", 2, rayQueries.get())
        } finally {
            audioEngine.release()
        }

        // Spatial DSP mixer applies occlusion attenuation
        val mixer = AudioDspMixer()
        mixer.masterVolume = 1f
        val clearFrame = mixer.computeSpatialDsp(
            SpatialAudioSourceSnapshot(
                id = "s1",
                pos = Vec3(0f, 0f, 10f),
                velocity = Vec3.ZERO,
                baseFreqHz = 300f,
                volume = 1f,
                playbackSpeed = 1f,
                rollOffMaxDistance = 100f,
                occlusionFactor = 0f
            )
        )
        val occludedFrame = mixer.computeSpatialDsp(
            SpatialAudioSourceSnapshot(
                id = "s1",
                pos = Vec3(0f, 0f, 10f),
                velocity = Vec3.ZERO,
                baseFreqHz = 300f,
                volume = 1f,
                playbackSpeed = 1f,
                rollOffMaxDistance = 100f,
                occlusionFactor = 1f
            )
        )
        assertTrue(occludedFrame.leftGain < clearFrame.leftGain)
    }

    @Test
    fun `real assets content folder decodes dds particles, font families with mixed rbxassetid faces, meshes, and mannequin rbxms`() {
        val assetsRoot = listOf(File("assets"), File("../assets")).firstOrNull { File(it, "content").isDirectory }
        assumeTrue("Root assets/ folder not present", assetsRoot != null)
        val extRoot = assetsRoot!!
        val (tmpRoot, _) = testContext("real_assets_probe")
        val resolver = RbxContentResolver(tmpRoot, File(tmpRoot, "cache"), extRoot)
        assertTrue(resolver.hasContent())

        // 1. All 15 particle .dds textures + noise.dds must decode cleanly
        val particleDds = resolver.listPaths("textures/particles", ".dds")
        assertTrue("Expected particle DDS textures in assets/content", particleDds.isNotEmpty())
        for (rel in particleDds) {
            val bytes = resolver.readBytes("rbxasset://$rel")
            assertNotNull("Missing $rel", bytes)
            val decoded = DdsDecoder.decode(bytes!!)
            assertNotNull("Failed to decode particle DDS: $rel", decoded)
            assertTrue(decoded!!.width > 0 && decoded.height > 0)
        }
        assertNotNull(DdsDecoder.decode(resolver.readBytes("rbxasset://textures/noise.dds")!!))

        // 2. Real font families (including SourceSansPro Black 900 -> fallback to local Bold, Legacy -> LegacyArial, Gotham -> Montserrat)
        assertNotNull(resolver.resolveGuiFontFile("rbxasset://fonts/families/SourceSansPro.json", "", 900, false))
        assertNotNull(resolver.resolveGuiFontFile("", "SourceSansBold", 700, false))
        assertNotNull(resolver.resolveGuiFontFile("", "Legacy", 400, false))
        assertNotNull(resolver.resolveGuiFontFile("", "Arial", 400, false))
        assertNotNull(resolver.resolveGuiFontFile("", "GothamBold", 700, false))
        assertNotNull(resolver.resolveGuiFontFile("", "Code", 400, false))

        // 3. Sky textures and material sphere meshes
        assertNotNull(resolver.readBytes("rbxasset://sky/sun.jpg"))
        assertNotNull(resolver.readBytes("rbxasset://sky/moon.jpg"))
        val sphereMesh = RobloxMeshDecoder.decodeFileMesh(resolver.readBytes("rbxasset://models/MaterialManager/sphere.mesh")!!)
        assertNotNull("sphere.mesh should decode", sphereMesh)
        assertTrue(sphereMesh!!.indices.isNotEmpty())

        // 4. Mannequin R15 / Rthro binary .rbxm models parse cleanly via RbxlBinaryParser
        for (rigRbxm in listOf("models/Thumbnails/Mannequins/R15.rbxm", "models/Thumbnails/Mannequins/Rthro.rbxm")) {
            val bytes = resolver.readBytes("rbxasset://$rigRbxm")
            assertNotNull("Missing $rigRbxm", bytes)
            val parsed = RbxlBinaryParser.parse(bytes!!)
            val parts = parsed.root.getDescendants().filter { it.isBasePart }
            assertTrue("Expected BaseParts inside $rigRbxm, found ${parts.size}", parts.size >= 10)
        }
        resolver.close()
    }
}
